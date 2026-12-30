/**
 * Installs an audio producer at document start, before the site's players run. The main page
 * uses a single 48 kHz Web Audio graph directly, or mixes players and graphs in the renderer.
 * A worklet sends 20 ms frames without playing them.
 * Where a site disallows worklets, a track reader can supply the same frames. No network,
 * storage or native calls except one-way PCM messages. Blocked media stays silent.
 */
package app.lumoremote

private const val PACK_AUDIO = """
function packAudio(send) {
    let frame = new Int16Array($PCM_BYTES / 2);
    let i = 0, signal = 0, quiet = 0;
    const sample = x => Math.max(-32768, Math.min(32767, Math.round(x * 32768)));
    return (left, right = left) => {
        for (let n = 0; n < left.length; n++) {
            const a = sample(left[n]), b = sample(right[n]);
            frame[i++] = a;
            frame[i++] = b;
            signal |= a | b;
            if (i === frame.length) {
                // After a short tail the sender already supplies silence. Stop crossing the
                // WebView boundary while a player is paused or the site has no sound.
                if (signal) quiet = 0;
                if (quiet < 10) {
                    send(frame.buffer);
                    frame = new Int16Array($PCM_BYTES / 2);
                    if (!signal) quiet++;
                }
                i = 0;
                signal = 0;
            }
        }
    };
}
"""

internal const val PAGE_AUDIO_SCRIPT = """
(() => {
    const channel = window.LumoPageAudio;
    delete window.LumoPageAudio;
    if (!channel || window !== window.top || !window.AudioContext) return;
    const send = channel.postMessage.bind(channel);
    const players = new WeakSet();
    const outputs = new WeakMap();
    const connect = AudioNode.prototype.connect;
    const disconnect = AudioNode.prototype.disconnect;
    let mixer, bus, direct;
    $PACK_AUDIO
    function stereo(ctx) {
        const gain = ctx.createGain();
        gain.channelCountMode = "explicit";
        gain.channelCount = 2;
        return gain;
    }
    async function readTrack() {
        const pack = packAudio(send);
        const output = mixer.createMediaStreamDestination();
        const track = output.stream.getAudioTracks()[0];
        const processor = new MediaStreamTrackProcessor({track, maxBufferSize: 32});
        const reader = processor.readable.getReader();
        bus.connect(output);
        while (true) {
            const {done, value} = await reader.read();
            if (done) return;
            try {
                const samples = planeIndex => {
                    const data = new Float32Array(value.numberOfFrames);
                    value.copyTo(data, {planeIndex, format: "f32-planar"});
                    return data;
                };
                pack(samples(0), samples(1));
            } finally {
                value.close();
            }
        }
    }
    // The shared mixer has no direct owner. Once installed it lasts for the page.
    async function start(ctx, gain, owner) {
        try {
            const module = `
                $PACK_AUDIO
                registerProcessor("lumo-stereo", class extends AudioWorkletProcessor {
                    constructor() {
                        super();
                        this.pack = packAudio(data => this.port.postMessage(data, [data]));
                    }
                    process(inputs) {
                        const [left, right] = inputs[0];
                        if (left) this.pack(left, right);
                        return true;
                    }
                });
            `;
            const url = URL.createObjectURL(new Blob([module], {type: "text/javascript"}));
            try {
                await ctx.audioWorklet.addModule(url);
            } finally {
                URL.revokeObjectURL(url);
            }
            // A second player or a closed context can retire the direct path during addModule.
            if (owner !== direct || ctx.state === "closed") return;
            const node = new AudioWorkletNode(ctx, "lumo-stereo");
            node.port.onmessage = event => {
                if (owner === direct && ctx.state !== "closed" &&
                    event.data instanceof ArrayBuffer && event.data.byteLength === $PCM_BYTES) send(event.data);
            };
            // Bypass the page hook for this silent output, or it would route back to its input.
            connect.call(node, ctx.destination);
            connect.call(gain, node);
            if (owner) owner.node = node;
        } catch {
            if (owner !== direct || ctx.state === "closed") return;
            if (owner) input();
            else return readTrack();
        }
    }
    function retire(owner) {
        direct = undefined;
        if (owner.node) {
            owner.node.port.onmessage = null;
            owner.node.port.close();
            disconnect.call(owner.node);
            disconnect.call(owner.gain, owner.node);
            owner.node = null;
        }
    }
    function bridge(ctx, sink) {
        const output = ctx.createMediaStreamDestination();
        const source = sink.context.createMediaStreamSource(output.stream);
        connect.call(source, sink);
        ctx.addEventListener("statechange", () => {
            if (ctx.state === "closed") disconnect.call(source);
            else if (ctx.state === "running" && sink.context.state === "suspended")
                sink.context.resume().catch(() => {});
        });
        return output;
    }
    function input() {
        if (!bus) {
            const ctx = new AudioContext({sampleRate: $CAST_SAMPLE_RATE, sinkId: {type: "none"}});
            const sink = stereo(ctx);
            // Keep the page-facing gain stable for disconnect(destination) and reconnect calls.
            if (direct && direct.ctx.state !== "closed") {
                try {
                    connect.call(direct.gain, bridge(direct.ctx, sink));
                } catch (error) {
                    ctx.close().catch(() => {});
                    throw error;
                }
            }
            if (direct) retire(direct);
            mixer = ctx;
            bus = sink;
            start(mixer, bus).catch(() => {});
        }
        if (mixer.state === "suspended") mixer.resume().catch(() => {});
        return bus;
    }
    function route(player) {
        if (!(player instanceof HTMLMediaElement) || players.has(player) || player.mediaKeys) return;
        try {
            const sink = input();
            mixer.createMediaElementSource(player).connect(sink);
            players.add(player);
        } catch {
            // The site's own Web Audio graph may already own this element.
        }
    }
    document.addEventListener("playing", event => route(event.target), true);
    const play = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function(...args) {
        const result = play.apply(this, args);
        // Detached audio and players inside a shadow root do not send "playing" to document.
        if (this.getRootNode() !== document) result.then(() => route(this), () => {});
        return result;
    };

    // A site's own audio graph can have a different sample rate. Mix only its final output.
    AudioNode.prototype.connect = function(target, ...args) {
        const ctx = this.context;
        if (ctx === mixer || !(ctx instanceof AudioContext) || target !== ctx.destination)
            return connect.call(this, target, ...args);
        let output = outputs.get(ctx);
        if (!output) {
            try {
                if (!mixer && !direct && ctx.sampleRate === $CAST_SAMPLE_RATE) {
                    // One graph needs neither a MediaStream buffer nor a second audio clock.
                    output = stereo(ctx);
                    const owner = {ctx, gain: output};
                    direct = owner;
                    ctx.addEventListener("statechange", () => {
                        if (ctx.state === "closed" && direct === owner) retire(owner);
                    });
                    start(ctx, output, owner).catch(() => {});
                } else {
                    output = bridge(ctx, input());
                }
                outputs.set(ctx, output);
            } catch {
                return connect.call(this, target, ...args);
            }
        }
        connect.call(this, output, ...args);
        return target;
    };
    AudioNode.prototype.disconnect = function(...args) {
        const ctx = this.context;
        if (args[0] === ctx.destination && outputs.has(ctx)) args[0] = outputs.get(ctx);
        return disconnect.apply(this, args);
    };
})();
"""

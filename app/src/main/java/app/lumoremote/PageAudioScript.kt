/**
 * Installs an audio producer at document start, before the site's players run. The main page
 * mixes media and Web Audio in the renderer. A worklet sends 20 ms frames without playing them.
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
    let mixer, bus;
    $PACK_AUDIO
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
    async function start() {
        let node;
        try {
            const module = `
                $PACK_AUDIO
                registerProcessor("stereo", class extends AudioWorkletProcessor {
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
                await mixer.audioWorklet.addModule(url);
            } finally {
                URL.revokeObjectURL(url);
            }
            node = new AudioWorkletNode(mixer, "stereo");
            node.port.onmessage = event => send(event.data);
        } catch {
            return readTrack();
        }
        // Only the input is read. The output to the already muted WebView stays at zero.
        bus.connect(node);
        node.connect(mixer.destination);
    }
    function input() {
        if (!bus) {
            mixer = new AudioContext({sampleRate: $CAST_SAMPLE_RATE, sinkId: {type: "none"}});
            bus = mixer.createGain();
            bus.channelCountMode = "explicit";
            bus.channelCount = 2;
            start().catch(() => {});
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
    const connect = AudioNode.prototype.connect;
    const disconnect = AudioNode.prototype.disconnect;
    AudioNode.prototype.connect = function(target, ...args) {
        const ctx = this.context;
        if (ctx === mixer || !(ctx instanceof AudioContext) || target !== ctx.destination)
            return connect.call(this, target, ...args);
        let output = outputs.get(ctx);
        if (!output) {
            try {
                const sink = input();
                output = ctx.createMediaStreamDestination();
                const source = mixer.createMediaStreamSource(output.stream);
                source.connect(sink);
                outputs.set(ctx, output);
                ctx.addEventListener("statechange", () => {
                    if (ctx.state === "closed") source.disconnect();
                });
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

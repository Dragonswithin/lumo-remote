/**
 * Supplies an in-memory Cast timing page on the WebView request thread. No blocking work, external
 * resources or persistence. Each visual cue starts its quiet tone in the same animation callback.
 * Missing Web Audio leaves the counter stopped so the test cannot mistake it for a working clip.
 */
package app.lumoremote.testing

import android.webkit.WebResourceResponse

internal fun castTvClip(): WebResourceResponse {
    val html = """
        <!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
        body { margin:0; width:1280px; height:720px; overflow:hidden; background:#101820; color:white }
        header { position:absolute; left:92px; top:70px; font:700 28px sans-serif; letter-spacing:4px }
        section { position:absolute; top:305px; color:#91ecfa; font:700 22px sans-serif; letter-spacing:3px }
        output { display:block; width:384px; height:96px; color:white; font:700 78px/96px monospace;
                 letter-spacing:0; contain:strict }
        #flash { position:absolute; left:512px; top:232px; width:256px; height:256px; background:white;
                 outline:2px solid #456175; opacity:0; will-change:opacity }
        #rail { position:absolute; left:92px; top:568px; width:1096px; height:52px; background:#293d4b }
        #mark { width:36px; height:52px; background:#91ecfa; will-change:transform }
        </style>
        <header>LUMO REMOTE</header>
        <section style="left:92px">FRAME<output id="number"></output></section>
        <section style="left:852px">TIME IN MS<output id="time"></output></section>
        <div id="flash"></div>
        <div id="rail"><div id="mark"></div></div>
        <script>
        const number = document.getElementById('number');
        const time = document.getElementById('time');
        const mark = document.getElementById('mark');
        const flash = document.getElementById('flash');
        const audio = new AudioContext({sampleRate:48000});
        const tone = audio.createOscillator();
        tone.frequency.value = 600;
        const gain = audio.createGain();
        gain.gain.value = 0;
        tone.connect(gain);
        gain.connect(audio.destination);
        tone.start();
        let frame = 0;
        let start, next = 1000, off = 0;
        function draw(now) {
            if (start === undefined) start = now;
            const ms = now - start;
            // currentTime can advance by many render blocks between animation frames. Trigger
            // both events here so that a whole flash can never be skipped between two frames.
            if (ms >= next) {
                next += 5000;
                off = ms + 80;
                const at = audio.currentTime;
                gain.gain.setValueAtTime(10 ** (-30 / 20), at);
                gain.gain.setValueAtTime(0, at + 0.080);
                flash.style.opacity = '1';
            } else if (off && ms >= off) {
                off = 0;
                flash.style.opacity = '0';
            }
            number.textContent = String(++frame).padStart(6, '0');
            time.textContent = String(Math.floor(ms)).padStart(6, '0');
            const x = Math.round(1060 * Math.abs((ms / 1000) % 2 - 1));
            mark.style.transform = 'translateX(' + x + 'px)';
            requestAnimationFrame(draw);
        }
        audio.resume().then(() => requestAnimationFrame(draw));
        </script>
    """.trimIndent()
    return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
}

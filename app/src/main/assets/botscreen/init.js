// Android WebView's hardware AVC VideoDecoder can hang indefinitely on
// decoder.flush() during noVNC's top-level H.264 probe in core/util/browser.js,
// deadlocking module load before viewer.js runs. Disable WebCodecs H.264 probing
// so noVNC negotiates Tight/ZRLE/JPEG reliably.
try {
    delete window.VideoDecoder;
} catch (_) {}
if ("VideoDecoder" in window && window.VideoDecoder && typeof window.VideoDecoder.isConfigSupported === "function") {
    try {
        window.VideoDecoder.isConfigSupported = () => Promise.resolve({ supported: false });
    } catch (_) {}
}

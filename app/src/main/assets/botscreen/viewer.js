import RFB from "./core/rfb.js";
import KeyTable from "./core/input/keysym.js";
import keysyms from "./core/input/keysymdef.js";
import { initLogging } from "./core/util/logging.js";

initLogging("none");

const host = window.BotScreenHost;
const keyboard = document.getElementById("keyboard");
const channel = {
    binaryType: "arraybuffer",
    protocol: "",
    readyState: WebSocket.CONNECTING,
    onopen: null,
    onclose: null,
    onmessage: null,
    onerror: null,
    send(bytes) {
        host.send(btoa(String.fromCharCode(...bytes)));
    },
    close() {
        if (this.readyState === WebSocket.CLOSED) return;
        this.readyState = WebSocket.CLOSED;
        host.failed();
    },
};

const rfb = new RFB(document.getElementById("screen"), channel, { shared: true });
rfb.viewOnly = true;
rfb.focusOnClick = false;
rfb.scaleViewport = true;
rfb.resizeSession = false;
rfb.addEventListener("connect", () => host.connected());
rfb.addEventListener("disconnect", () => host.failed());
rfb.addEventListener("credentialsrequired", () => host.failed());

window.hermesBotScreen = {
    receive(frames) {
        if (channel.readyState !== WebSocket.OPEN) return false;
        for (const frame of frames) {
            const bytes = Uint8Array.from(atob(frame), character => character.charCodeAt(0));
            channel.onmessage({ data: bytes.buffer });
            if (channel.readyState !== WebSocket.OPEN) return false;
        }
        return true;
    },
    control(allowed) {
        rfb.viewOnly = !allowed;
        if (!allowed) {
            keyboard.value = "";
            keyboard.blur();
        }
    },
    focusKeyboard() {
        if (rfb.viewOnly) return false;
        keyboard.focus({ preventScroll: true });
        return document.activeElement === keyboard;
    },
    background(css) {
        rfb.background = css;
    },
};

let composing = false;
function sendText() {
    const text = keyboard.value;
    keyboard.value = "";
    if (rfb.viewOnly) return;
    for (const character of text) {
        if (character === "\n") rfb.sendKey(KeyTable.XK_Return, "Enter");
        else rfb.sendKey(keysyms.lookup(character.codePointAt(0)));
    }
}

keyboard.addEventListener("compositionstart", () => { composing = true; });
keyboard.addEventListener("compositionend", () => {
    composing = false;
    sendText();
});
keyboard.addEventListener("input", event => {
    if (composing || event.isComposing || rfb.viewOnly) return;
    if (event.inputType === "deleteContentBackward") rfb.sendKey(KeyTable.XK_BackSpace, "Backspace");
    else sendText();
});
keyboard.addEventListener("keydown", event => {
    if (composing || event.isComposing || rfb.viewOnly) return;
    const keys = {
        Backspace: KeyTable.XK_BackSpace, Enter: KeyTable.XK_Return, Tab: KeyTable.XK_Tab,
        Escape: KeyTable.XK_Escape, ArrowLeft: KeyTable.XK_Left, ArrowRight: KeyTable.XK_Right,
        ArrowUp: KeyTable.XK_Up, ArrowDown: KeyTable.XK_Down, Delete: KeyTable.XK_Delete,
    };
    if (!(event.key in keys)) return;
    event.preventDefault();
    rfb.sendKey(keys[event.key], event.code || event.key);
});

channel.readyState = WebSocket.OPEN;
channel.onopen();
host.ready();

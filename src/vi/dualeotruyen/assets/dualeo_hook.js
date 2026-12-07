try {
    Object.defineProperty(Navigator.prototype, "webdriver", { get: () => false });
    Object.defineProperty(navigator, "webdriver", { get: () => false });
} catch (e) {}

// The site may hand out http:// image URLs; the reader page is https, so upgrade
// them to avoid mixed-content blocking. This is protocol handling, not site logic.
const upgrade = (value) =>
    typeof value === "string" && value.startsWith("http://") ? "https://" + value.slice(7) : value;

const srcDescriptor = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, "src");
Object.defineProperty(HTMLImageElement.prototype, "src", {
    get: srcDescriptor.get,
    set(value) {
        srcDescriptor.set.call(this, upgrade(value));
    },
});

const setAttribute = Element.prototype.setAttribute;
Element.prototype.setAttribute = function (name, value) {
    if (name === "src" || name === "srcset") value = upgrade(value);
    return setAttribute.apply(this, arguments);
};

window.__DUET_PASS__ = (payload) => window.__DUET_BRIDGE__.postMessage(payload);
window.__DUET_REJECT__ = (message) => window.__DUET_ERROR_BRIDGE__.postMessage(message);

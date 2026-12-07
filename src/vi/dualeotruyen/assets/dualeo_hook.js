// Bridge is installed by the extension before this hook runs; nothing here may
// abort early, so every patch is wrapped individually.
try {
    Object.defineProperty(Navigator.prototype, "webdriver", { get: () => false });
    Object.defineProperty(navigator, "webdriver", { get: () => false });
} catch (e) {}

// The site may hand out http:// image URLs; the reader page is https, so upgrade
// them to avoid mixed-content blocking. This is protocol handling, not site logic.
const upgrade = (value) =>
    typeof value === "string" && value.startsWith("http://") ? "https://" + value.slice(7) : value;

// Each patch is isolated: a failure here must never abort the rest of the hook.
try {
    const srcDescriptor = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, "src");
    if (srcDescriptor && srcDescriptor.set) {
        Object.defineProperty(HTMLImageElement.prototype, "src", {
            configurable: true,
            enumerable: srcDescriptor.enumerable,
            get: srcDescriptor.get,
            set(value) {
                srcDescriptor.set.call(this, upgrade(value));
            },
        });
    }
} catch (e) {}

try {
    const setAttribute = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function (name, value) {
        if (name === "src" || name === "srcset") value = upgrade(value);
        return setAttribute.apply(this, arguments);
    };
} catch (e) {}


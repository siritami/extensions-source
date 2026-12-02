// Injected as <script type="module">, so the reader's decoder module can be imported.
// The reader's own decoder derives the key, signs the token and decrypts the page
// list, so none of that has to be reproduced here.
(async () => {
    // The hook substitutes these names per run, so the capture script never depends on
    // a fixed global that a page script could shadow.
    const pass = window.__DCN_PASS_NAME__;
    const reject = window.__DCN_REJECT_NAME__;
    if (!pass || !reject) return;

    // The site's page-list endpoint. The decoder hands back only the path suffix, so
    // this prefix has to come from somewhere; it is the one value that cannot be read
    // off the page.
    const API_PREFIX = "/_c";

    // The endpoint answers 403 unless the request looks like the site's own XHR.
    const XHR_HEADERS = { "X-Requested-With": "XMLHttpRequest" };

    const RETRIES = 10;
    const RETRY_DELAY_MS = 800;

    const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
    let lastError = null;

    // The reader marks its container with the cipher attributes, so that is the anchor
    // to follow rather than an id or class that a redesign can rename.
    const findReader = () => document.querySelector("[data-cipher-path]");

    // Chapter images are the only elements the reader numbers, and the number is the
    // page order, so neither a class name nor DOM order has to be trusted.
    const collectImages = (root) => {
        const images = [...root.querySelectorAll("img[data-index]")];
        if (!images.length) return null;
        const pages = images
            .sort((a, b) => Number(a.dataset.index) - Number(b.dataset.index))
            .map((img) => img.dataset.src || img.getAttribute("src") || "")
            .filter((src) => /^https?:/.test(src));
        return pages.length ? pages : null;
    };

    const isProtected = (root) => Boolean(root.dataset.cipherDecoder && root.dataset.cipherPath);

    const readCipher = async (root) => {
        const decoder = root.dataset.cipherDecoder;
        const path = root.dataset.cipherPath;
        if (!decoder || !path) return null;

        // The attribute is site-relative, and import() has no base URL of its own.
        const module = await import(new URL(decoder, document.baseURI).href);
        const reader = module.default;
        if (!reader || typeof reader.open !== "function") {
            lastError = "decoder has no open()";
            return null;
        }

        const pages = await reader.open(path, async (suffix) => {
            const response = await fetch(API_PREFIX + suffix, {
                credentials: "same-origin",
                headers: XHR_HEADERS,
            });
            if (!response.ok) throw new Error("pages " + response.status);
            return response.json();
        });
        if (!Array.isArray(pages) || !pages.length) {
            lastError = "decoder returned no pages";
            return null;
        }

        return {
            p: pages.map((page) => page.src),
            s: pages.map((page) => page.key || null),
        };
    };

    // Returns the payload to send, or null when the reader is not ready yet.
    const attempt = async () => {
        // A cipher chapter's images are scrambled strips; only the decoder can order
        // them, so a failure here must not hand back unusable URLs. A reader element
        // without both cipher attributes is a plain chapter, so the DOM is enough.
        const root = findReader();
        if (root && isProtected(root)) {
            try {
                const cipher = await readCipher(root);
                return cipher ? JSON.stringify(cipher) : null;
            } catch (e) {
                if (e && e.code === "login_required") return JSON.stringify({ error: "login" });
                lastError = String((e && e.message) || e);
                return null;
            }
        }

        const pages = collectImages(document);
        return pages ? JSON.stringify({ p: pages }) : null;
    };

    for (let i = 0; i < RETRIES; i++) {
        try {
            const payload = await attempt();
            if (payload) {
                pass(payload);
                return;
            }
        } catch (e) {
            lastError = String((e && e.message) || e);
        }
        await sleep(RETRY_DELAY_MS);
    }
    pass(JSON.stringify({ error: "empty", detail: lastError }));
})();

// Injected as <script type="module">, so the reader's decoder module can be imported.
// The reader's own decoder derives the key, signs the token, decrypts the page list and
// paints the descrambled page, so none of that has to be reproduced here.
(async () => {
    // The hook substitutes these names per run, so the capture script never depends on
    // a fixed global that a page script could shadow.
    const pass = window.__DCN_PASS_NAME__;
    const reject = window.__DCN_REJECT_NAME__;
    if (!pass || !reject) return;

    // The site's own reader fetches the page list, and the hook records that response, so
    // neither the endpoint path nor its headers have to be reproduced here.
    const CAPTURED = window.__dcnCaptured || [];

    // WebP keeps a descrambled page around 90 KB where PNG needs about 1 MB.
    const OUTPUT_MIME = "image/webp";
    const OUTPUT_QUALITY = 0.9;

    const RETRIES = 10;
    const RETRY_DELAY_MS = 800;

    // How long to wait for the reader's own page-list response to show up in the capture.
    // The site fetches it while the page loads, so it is normally already there.
    const CAPTURE_POLLS = 30;
    const CAPTURE_POLL_DELAY_MS = 100;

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

    // The page image is fetched and handed to the canvas as a blob URL, which is
    // same-origin, so the canvas stays readable without asking the CDN for CORS.
    const loadImage = async (src) => {
        const response = await fetch(src);
        if (!response.ok) throw new Error("image " + response.status);
        const url = URL.createObjectURL(await response.blob());
        try {
            return await new Promise((resolve, reject) => {
                const img = new Image();
                img.onload = () => resolve(img);
                img.onerror = () => reject(new Error("image load failed"));
                img.src = url;
            });
        } finally {
            URL.revokeObjectURL(url);
        }
    };

    // The reader's own paint() descrambles the strips into the canvas, so the scramble
    // algorithm never has to be reproduced here.
    const paintPage = async (reader, page) => {
        const img = await loadImage(page.src);
        const canvas = document.createElement("canvas");
        await reader.paint(canvas, img, page.key);
        if (!canvas.width || !canvas.height) throw new Error("paint produced an empty canvas");
        return canvas.toDataURL(OUTPUT_MIME, OUTPUT_QUALITY);
    };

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
            // The reader asks for the page list by path suffix; the hook already recorded
            // the response the site fetched for it, so wait for that instead of issuing a
            // request whose headers would have to be guessed.
            for (let i = 0; i < CAPTURE_POLLS; i++) {
                const hit = CAPTURED.find((entry) => entry.url.endsWith(suffix));
                if (hit) return JSON.parse(hit.body);
                await sleep(CAPTURE_POLL_DELAY_MS);
            }
            throw new Error("no captured response for " + suffix);
        });
        if (!Array.isArray(pages) || !pages.length) {
            lastError = "decoder returned no pages";
            return null;
        }

        // A scrambled page is only usable once the reader has painted it, so every page
        // carrying a key is painted here and sent as image data instead of a URL.
        const out = [];
        for (const page of pages) {
            const src = String((page && page.src) || "");
            const key = (page && page.key) || null;
            if (!src || !key) {
                out.push({ src, data: null });
                continue;
            }
            if (typeof reader.paint !== "function") {
                lastError = "decoder has no paint()";
                return null;
            }
            out.push({ src, data: await paintPage(reader, { src, key }) });
        }
        return out;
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
                return cipher ? JSON.stringify({ p: cipher }) : null;
            } catch (e) {
                if (e && e.code === "login_required") return JSON.stringify({ error: "login" });
                lastError = String((e && e.message) || e);
                return null;
            }
        }

        const pages = collectImages(document);
        return pages ? JSON.stringify({ p: pages.map((src) => ({ src, data: null })) }) : null;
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

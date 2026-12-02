(() => {
    const bridge = window.__DCN_BRIDGE__;
    if (!bridge) return;

    // onPageFinished can fire more than once for a page; only the first run counts.
    if (window.__DCN_HOOK_RUNNING__) return;
    window.__DCN_HOOK_RUNNING__ = true;

    let sent = false;
    const send = (payload) => {
        if (sent) return;
        sent = true;
        try {
            bridge.postMessage(payload);
        } catch (e) {}
    };

    // Chapters without a cipher list their images straight in the DOM.
    const collectDom = () => {
        const root = document.getElementById("chapter-content");
        if (!root) return null;
        const pages = [];
        root.querySelectorAll("img.chapter-img").forEach((img) => {
            const src = img.getAttribute("data-src") || img.getAttribute("src") || "";
            if (/^https?:/.test(src)) pages.push(src);
        });
        return pages.length ? pages : null;
    };

    // The reader's own decoder module derives the key, signs the token and decrypts the
    // page list, so none of that has to be reproduced here.
    const readCipher = async (root) => {
        const decoder = root.dataset.cipherDecoder;
        const path = root.dataset.cipherPath;
        if (!decoder || !path) return null;

        const module = await import(decoder);
        const reader = module.default;
        if (!reader || typeof reader.open !== "function") return null;

        const pages = await reader.open(path, async (suffix) => {
            const response = await fetch("/_c" + suffix, {
                credentials: "same-origin",
                headers: { Accept: "application/json", "X-Requested-With": "XMLHttpRequest" },
            });
            if (!response.ok) throw new Error("pages " + response.status);
            return response.json();
        });
        if (!Array.isArray(pages) || !pages.length) return null;

        return {
            p: pages.map((page) => page.src),
            s: pages.map((page) => page.key || null),
        };
    };

    // Returns the payload to send, or null when the reader is not ready yet.
    const attempt = async () => {
        const root = document.getElementById("chapter-content");
        if (!root) return null;

        // A cipher chapter's images are scrambled strips; only the decoder can order
        // them, so a failure here must fall through to the Kotlin path instead of
        // handing back unusable URLs.
        if (root.dataset.cipherPath) {
            try {
                const cipher = await readCipher(root);
                return cipher ? JSON.stringify(cipher) : null;
            } catch (e) {
                if (e && e.code === "login_required") return JSON.stringify({ error: "login" });
                return null;
            }
        }

        const dom = collectDom();
        return dom ? JSON.stringify({ p: dom }) : null;
    };

    // The reader's module registry is only usable once the page's own scripts have run,
    // so retry briefly instead of reading straight away.
    let attempts = 0;
    const start = () => {
        attempts++;
        setTimeout(() => {
            attempt()
                .then((payload) => {
                    if (payload) {
                        send(payload);
                    } else if (attempts < 10) {
                        start();
                    } else {
                        send(JSON.stringify({ error: "empty" }));
                    }
                })
                .catch((e) => {
                    if (attempts < 10) {
                        start();
                    } else {
                        send(JSON.stringify({ error: String((e && e.message) || e) }));
                    }
                });
        }, 800);
    };

    start();
})();

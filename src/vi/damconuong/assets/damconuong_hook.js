(() => {
    // Runs before any page script. Exposes the two bridge senders the capture script
    // calls back through. The names are substituted per run so a page script cannot
    // collide with them.
    window.__DCN_PASS_NAME__ = (payload) => {
        try {
            window.__DCN_BRIDGE__.postMessage(payload);
        } catch (e) {}
    };
    window.__DCN_REJECT_NAME__ = (message) => {
        try {
            window.__DCN_ERROR_BRIDGE__.postMessage(message);
        } catch (e) {}
    };
})();

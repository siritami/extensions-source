/* Early hook: let the site's own packer build the viewer engine and capture its viewer config. */
(function() {
    'use strict';
    const TAG = 'LxHentaiDebug JS';
    function debug(message, error) {
        console.error(TAG + ' | ' + message + (error ? '\n' + (error.stack || error) : ''));
    }

    if (window.__lxNativeFunction) {
        debug('hook already installed');
        return;
    }
    const nativeFunction = window.Function;
    window.__lxNativeFunction = nativeFunction;
    window.__lxNativeEval = window.eval;
    debug('hook installed; native Function saved');

    function scheduleReloadForKey() {
        try {
            if (window.__lxKeyReloadScheduled) return;
            window.__lxKeyReloadScheduled = true;
            const tries = parseInt(sessionStorage.getItem('lxKeyReload') || '0', 10) || 0;
            if (tries < 6) {
                sessionStorage.setItem('lxKeyReload', String(tries + 1));
                debug('engine variant without viewer key; reloading (attempt ' + (tries + 1) + ')');
                setTimeout(function() {
                    try { window.location.reload(); } catch (e) {}
                }, 300);
            } else {
                debug('viewer key still missing after ' + tries + ' reload attempts');
            }
        } catch (e) {
            debug('reload scheduling failed', e);
        }
    }

    function captureIfViewer(code) {
        if (typeof code !== 'string') return code;
        if (code.indexOf('var __lxV=') < 0) return code;
        debug('viewer engine intercepted: length=' + code.length);

        const vStart = code.indexOf('var __lxV=');
        const vEndMarker = code.indexOf('})();', vStart);
        if (vEndMarker < 0) {
            debug('viewer engine: __lxV end marker not found');
            return code;
        }
        let prefixEnd = vEndMarker + 5;
        // Engine layout with scheme (var __lxP=...) right after __lxV
        const pStart = code.indexOf('var __lxP=', prefixEnd);
        if (pStart >= 0 && pStart - prefixEnd < 80) {
            const pEnd = code.indexOf('})();', pStart);
            if (pEnd >= 0) prefixEnd = pEnd + 5;
        }
        // var __lxMfkid="..." may follow the scheme block
        const mStart = code.indexOf('var __lxMfkid', prefixEnd);
        if (mStart >= 0 && mStart - prefixEnd < 120) {
            const mEnd = code.indexOf('\n', mStart);
            if (mEnd > mStart) prefixEnd = mEnd;
        }

        const prefix = '(function(){' + code.substring(0, prefixEnd) +
            ';var p=(typeof __lxP==="object"&&__lxP)?__lxP:{};' +
            'var v=(typeof __lxV==="object"&&__lxV)?__lxV:{};' +
            'return JSON.stringify({m:(typeof v.m==="string")?v.m:"",t:v.t,u:v.u,' +
            'k:(typeof __lxMfkid==="string")?__lxMfkid:"",' +
            'a:(typeof p.a==="number"&&p.a>0)?p.a:3,b:(typeof p.b==="number"&&p.b>=0)?p.b:7,' +
            'c:(typeof p.c==="number"&&p.c>0)?p.c:31,d:(typeof p.d==="number"&&p.d>=0)?p.d:13,' +
            'f:(typeof p.f==="number"&&p.f>=0)?p.f:0});})()';
        debug('viewer prefix ready: prefixLength=' + prefix.length);
        try {
            const result = window.__lxNativeEval(prefix);
            debug('native prefix evaluation: type=' + typeof result + ', length=' + (result == null ? 'null' : result.length));
            if (typeof result !== 'string' || result.charAt(0) !== '{') {
                debug('viewer prefix produced no JSON object');
                return code;
            }
            const config = JSON.parse(result);
            if (!config.m) {
                debug('viewer key m missing in engine; fields=' + Object.keys(config).join(','));
                scheduleReloadForKey();
                return code;
            }
            try { sessionStorage.removeItem('lxKeyReload'); } catch (e) {}
            debug('viewer config ready: key length=' + config.m.length +
                ', scheme=' + [config.a, config.b, config.c, config.d, config.f].join(',') +
                ', mfKid=' + (config.k ? config.k.length : 0));
            window.lxViewerConfig.postMessage(result);
            debug('viewer config posted to Kotlin');
        } catch (e) {
            debug('viewer config prefix evaluation or bridge failed', e);
        }
        return code;
    }

    // Transparent proxy: keeps Function.prototype / instanceof / new Function behavior intact
    window.Function = new Proxy(nativeFunction, {
        apply(target, thisArg, args) {
            try {
                if (args.length) args[args.length - 1] = captureIfViewer(args[args.length - 1]);
            } catch (e) {
                debug('Function apply capture failed', e);
            }
            return Reflect.apply(target, thisArg, args);
        },
        construct(target, args, newTarget) {
            try {
                if (args.length) args[args.length - 1] = captureIfViewer(args[args.length - 1]);
            } catch (e) {
                debug('Function construct capture failed', e);
            }
            return Reflect.construct(target, args, newTarget);
        },
    });
})();

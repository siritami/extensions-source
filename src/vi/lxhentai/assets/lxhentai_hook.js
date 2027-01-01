/* Early hook: let the site's own packer supply the decoded engine and capture its viewer config. */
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
    window.__lxNativeFunction = window.Function;
    window.__lxNativeEval = window.eval;
    debug('hook installed; native Function and eval saved');

    function captureIfViewer(code) {
        if (typeof code !== 'string') {
            debug('script ignored: non-string code, type=' + typeof code);
            return code;
        }
        debug('script intercepted: length=' + code.length);
        if (code.indexOf('__lxMfkid') < 0) {
            debug('script ignored: __lxMfkid marker absent');
            return code;
        }
        const match = /__lxMfkid\s*=\s*["'][^"']+["']\s*;?/.exec(code);
        if (!match) {
            debug('viewer marker exists but mfKid assignment regex did not match');
            return code;
        }
        debug('viewer marker matched at=' + match.index + '; assignmentLength=' + match[0].length);
        const prefix = '(function(){' + code.substring(0, match.index + match[0].length) +
            'return JSON.stringify({m:__lxV.m,t:__lxV.t,u:__lxV.u,' +
            'a:__lxP.a,b:__lxP.b,c:__lxP.c,d:__lxP.d});})()';
        debug('viewer config prefix ready: engineLength=' + code.length + '; prefixLength=' + prefix.length);
        try {
            const result = window.__lxNativeEval(prefix);
            debug('native prefix evaluation: type=' + typeof result + ', length=' + (result == null ? 'null' : result.length));
            if (typeof result === 'string' && result.charAt(0) === '{') {
                debug('viewer config object ready; bridge present=' + !!window.lxViewerConfig);
                window.lxViewerConfig.postMessage(result);
                debug('viewer config posted to Kotlin');
            } else {
                debug('viewer prefix produced no JSON object; result type=' + typeof result);
            }
        } catch (e) {
            debug('viewer config prefix evaluation or bridge failed', e);
        }
        return code;
    }

    window.Function = function() {
        var args = Array.prototype.slice.call(arguments);
        debug('Function wrapper called: argument count=' + args.length);
        try {
            args[args.length - 1] = captureIfViewer(args[args.length - 1]);
            return window.__lxNativeFunction.apply(this, args);
        } catch (e) {
            debug('Function wrapper failed', e);
            throw e;
        }
    };
    window.eval = function(s) {
        debug('eval wrapper called: type=' + typeof s + ', length=' + (typeof s === 'string' ? s.length : 'n/a'));
        return window.__lxNativeFunction(captureIfViewer(s))();
    };
})();

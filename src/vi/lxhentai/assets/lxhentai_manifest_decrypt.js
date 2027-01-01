/* Decode a Livewire encrypted payload using the page's key and per-chapter XOR scheme. */
(() => {
  const TAG = 'LxHentaiDebug JS decoder';
  try {
    const base64 = __LX_PAYLOAD__;
    const key = new TextEncoder().encode(__LX_KEY__);
    console.error(TAG + ' | payloadLength=' + base64.length + ', keyBytesLength=' + key.length);

    const encrypted = Uint8Array.from(atob(base64), c => c.charCodeAt(0));
    console.error(TAG + ' | base64 decoded; encryptedBytes=' + encrypted.length);

    const scheme = [__LX_A__, __LX_B__, __LX_C__, __LX_D__, __LX_F__];
    console.error(TAG + ' | scheme=' + scheme.join(','));
    const decoded = encrypted.map((b, i) => {
      const ks = key[(i * scheme[0] + scheme[1]) % key.length];
      const ss = (i * scheme[2] + scheme[3]) & 255;
      return scheme[4] === 1 ? ((b - ks - ss) % 256 + 256) % 256 : (b ^ ks ^ ss);
    });
    const text = new TextDecoder().decode(decoded);
    console.error(TAG + ' | text decoded; length=' + text.length +
      ', startsObject=' + text.trim().startsWith('{') + ', prefix=' + text.substring(0, 14));
    return text;
  } catch (e) {
    console.error(TAG + ' | decode failed', e);
    return null;
  }
})()

// 普通局域网 HTTP 页面没有 SubtleCrypto，使用随 APK 分发的 JSEncrypt。
window.encryptParentPassword = function (pin, challenge) {
  const [nonce, key] = challenge.split('.');
  const rsa = new JSEncrypt();
  rsa.setPublicKey(key);
  const encrypted = rsa.encryptOAEP(nonce + ':' + pin);
  if (!encrypted) throw new Error('家长密码加密失败，请刷新页面');
  return Array.from(atob(encrypted), c => c.charCodeAt(0).toString(16).padStart(2, '0')).join('').padStart(512, '0');
};

// C surface for the CryptoKit Swift shim (CryptoKitShim.swift).
//
// CryptoKit has no Objective-C / C interface, so the Swift shim re-exposes the primitives we need
// through `@_cdecl` plain-C functions. This header declares exactly those functions so Kotlin/Native
// cinterop can bind them (see cryptokitshim.def). The symbols resolve from the static archive built
// from CryptoKitShim.swift and linked into the Apple test/binary by the cinterop linkerOpts.
//
// All byte buffers are (pointer, length); outputs are (pointer, capacity) plus a written-length
// out-parameter. Every function returns one of the status codes below; no secret or error text is
// ever returned through the status.

#ifndef BUFFER_CRYPTO_CRYPTOKIT_SHIM_H
#define BUFFER_CRYPTO_CRYPTOKIT_SHIM_H

#include <stdint.h>
#include <stddef.h>

#define BCKS_OK 0
#define BCKS_ERR_INPUT (-1)
#define BCKS_ERR_AUTH (-2)
#define BCKS_ERR_BUFFER (-3)
#define BCKS_ERR_INTERNAL (-4)
#define BCKS_ERR_PEER (-5)
// The user (or the system) dismissed an interactive prompt — a decision, not a failure. Only
// bcks_la_unlock_with_credential returns it; see PromptOutcome.UserCancelled on the Kotlin side.
#define BCKS_ERR_CANCELED (-6)
// Keychain refusals, classified from the OSStatus by bcks_keychain_classify. LOCKED: the item's
// protection class is unavailable until the device is unlocked (errSecInteractionNotAllowed), so a
// retry after unlock can succeed. DENIED: this process may not reach the item at all (missing
// entitlement, no access). CORRUPT: the stored item cannot be decoded. RETRY: the keychain is
// momentarily busy. A keychain prompt the user dismissed is BCKS_ERR_CANCELED, one they failed BCKS_ERR_AUTH.
#define BCKS_ERR_LOCKED (-7)
#define BCKS_ERR_DENIED (-8)
#define BCKS_ERR_CORRUPT (-9)
#define BCKS_ERR_RETRY (-10)
// An item already exists under the alias a put named; the put left it untouched.
#define BCKS_ERR_DUPLICATE (-11)
// No keychain answered (errSecNotAvailable, errSecNoDefaultKeychain, errSecNoSuchKeychain): a process without one, or
// one that is not up yet early in boot.
#define BCKS_ERR_NO_KEYCHAIN (-12)
// macOS: the keychain needs the user to unlock it or approve access, and this process may not prompt
// (errSecInteractionNotAllowed outside a UI session).
#define BCKS_ERR_INTERACTION (-13)

// AES-GCM.
int32_t bcks_aesgcm_seal(
    const uint8_t *keyPtr, size_t keyLen,
    const uint8_t *noncePtr, size_t nonceLen,
    const uint8_t *aadPtr, size_t aadLen,
    const uint8_t *ptPtr, size_t ptLen,
    uint8_t *ctOut, size_t ctCap,
    uint8_t *tagOut, size_t tagCap);

int32_t bcks_aesgcm_open(
    const uint8_t *keyPtr, size_t keyLen,
    const uint8_t *noncePtr, size_t nonceLen,
    const uint8_t *aadPtr, size_t aadLen,
    const uint8_t *ctPtr, size_t ctLen,
    const uint8_t *tagPtr, size_t tagLen,
    uint8_t *ptOut, size_t ptCap,
    size_t *ptLenOut);

// ChaCha20-Poly1305.
int32_t bcks_chachapoly_seal(
    const uint8_t *keyPtr, size_t keyLen,
    const uint8_t *noncePtr, size_t nonceLen,
    const uint8_t *aadPtr, size_t aadLen,
    const uint8_t *ptPtr, size_t ptLen,
    uint8_t *ctOut, size_t ctCap,
    uint8_t *tagOut, size_t tagCap);

int32_t bcks_chachapoly_open(
    const uint8_t *keyPtr, size_t keyLen,
    const uint8_t *noncePtr, size_t nonceLen,
    const uint8_t *aadPtr, size_t aadLen,
    const uint8_t *ctPtr, size_t ctLen,
    const uint8_t *tagPtr, size_t tagLen,
    uint8_t *ptOut, size_t ptCap,
    size_t *ptLenOut);

// Ed25519.
int32_t bcks_ed25519_public_key(
    const uint8_t *seedPtr, size_t seedLen,
    uint8_t *pubOut, size_t pubCap,
    size_t *pubLenOut);

int32_t bcks_ed25519_sign(
    const uint8_t *seedPtr, size_t seedLen,
    const uint8_t *msgPtr, size_t msgLen,
    uint8_t *sigOut, size_t sigCap,
    size_t *sigLenOut);

int32_t bcks_ed25519_verify(
    const uint8_t *pubPtr, size_t pubLen,
    const uint8_t *msgPtr, size_t msgLen,
    const uint8_t *sigPtr, size_t sigLen);

// X25519.
int32_t bcks_x25519_generate(
    uint8_t *privOut, size_t privCap, size_t *privLenOut,
    uint8_t *pubOut, size_t pubCap, size_t *pubLenOut);

int32_t bcks_x25519_public_key(
    const uint8_t *privPtr, size_t privLen,
    uint8_t *pubOut, size_t pubCap,
    size_t *pubLenOut);

int32_t bcks_x25519_agree(
    const uint8_t *privPtr, size_t privLen,
    const uint8_t *peerPtr, size_t peerLen,
    uint8_t *secretOut, size_t secretCap,
    size_t *secretLenOut);

// ECDH: reconstruct the ANSI X9.63 private representation (04 ‖ X ‖ Y ‖ K) from a bare scalar
// (curve: 256, 384, or 521). Lets the Security-framework agreement path accept a stored raw scalar,
// so the key-agreement private encoding is the same raw big-endian scalar on every platform.
int32_t bcks_ecdh_x963_from_scalar(
    int32_t curve,
    const uint8_t *scalarPtr, size_t scalarLen,
    uint8_t *x963Out, size_t x963Cap,
    size_t *x963LenOut);

// EC public point from a bare scalar (curve: 256, 384, or 521): emits the uncompressed point
// (0x04 || X || Y). BCKS_ERR_INPUT when CryptoKit rejects the scalar.
int32_t bcks_ec_public_from_scalar(
    int32_t curve,
    const uint8_t *scalarPtr, size_t scalarLen,
    uint8_t *out, size_t outCap,
    size_t *outLenOut);

// EC point decompression (curve: 256, 384, or 521): SEC1 compressed (0x02/0x03 || X) -> uncompressed
// (0x04 || X || Y) via CryptoKit. Returns BCKS_ERR_INPUT for an off-curve point and BCKS_ERR_INTERNAL
// when the running OS predates CryptoKit's compressed-point support (macOS 13 / iOS 16 / watchOS 9 /
// tvOS 16); the Kotlin actual maps the latter to UnsupportedOperationException.
int32_t bcks_ec_decompress(
    int32_t curve,
    const uint8_t *pointPtr, size_t pointLen,
    uint8_t *out, size_t outCap,
    size_t *outLenOut);

// ECDSA signing from a bare scalar (curve: 256, 384, or 521).
int32_t bcks_ecdsa_sign_from_scalar(
    int32_t curve,
    const uint8_t *scalarPtr, size_t scalarLen,
    const uint8_t *msgPtr, size_t msgLen,
    uint8_t *sigOut, size_t sigCap,
    size_t *sigLenOut);

// Secure Enclave (hardware-backed P-256 signing).
int32_t bcks_secure_enclave_available(void);

// Generates and discards one Enclave P-256 signing key. BCKS_OK when the Enclave minted it,
// BCKS_ERR_DENIED when this binary lacks the entitlement the Enclave requires (stable for the life of
// the process), BCKS_ERR_LOCKED while the device is locked, BCKS_ERR_INTERNAL for any other refusal
// (which a later probe may not repeat). Enclave keys that are not bound to user authentication are
// AfterFirstUnlockThisDeviceOnly with privateKeyUsage; an Enclave operation on a key whose class is
// unavailable because the device is locked answers BCKS_ERR_LOCKED.
int32_t bcks_secure_enclave_probe(void);

int32_t bcks_secure_enclave_p256_generate(
    uint8_t *blobOut, size_t blobCap, size_t *blobLenOut,
    uint8_t *pointOut, size_t pointCap, size_t *pointLenOut);

int32_t bcks_secure_enclave_p256_sign(
    const uint8_t *blobPtr, size_t blobLen,
    const uint8_t *msgPtr, size_t msgLen,
    uint8_t *sigOut, size_t sigCap,
    size_t *sigLenOut);

// User-authentication binding (LocalAuthentication + SecAccessControl). LocalAuthentication does
// not exist on every Apple platform (no tvOS): bcks_la_context_create returns 0 there and the
// Kotlin side surfaces a typed unsupported/authenticator-required error instead.

// Creates a LocalAuthentication context carrying the user-facing prompt reason (UTF-8).
// Returns an opaque handle (> 0), or 0 when LocalAuthentication is unavailable.
int64_t bcks_la_context_create(const char *reasonUtf8);

// Invalidates and releases a context created by bcks_la_context_create. Idempotent.
void bcks_la_context_release(int64_t handle);

// Evaluates the context's auth policy, prompting the user (method: 1 = biometric or device
// credential, 2 = biometric only). interactionAllowed == 0 fails instead of prompting. BLOCKING —
// call off the main thread. BCKS_OK on success, BCKS_ERR_AUTH on denial.
int32_t bcks_la_evaluate(int64_t handle, int32_t method, int32_t interactionAllowed);

// Generates a Secure Enclave P-256 signing key bound to user authentication via SecAccessControl
// (authReq: 1 = userPresence, 2 = biometryCurrentSet). Outputs match
// bcks_secure_enclave_p256_generate; BCKS_ERR_AUTH when LocalAuthentication refuses the binding.
int32_t bcks_secure_enclave_p256_generate_ac(
    int32_t authReq,
    uint8_t *blobOut, size_t blobCap, size_t *blobLenOut,
    uint8_t *pointOut, size_t pointCap, size_t *pointLenOut);

// Signs with the Enclave key reconstructed from its blob, authorized through the LAContext behind
// laHandle (0 = no context). BCKS_ERR_AUTH when user authentication was denied.
int32_t bcks_secure_enclave_p256_sign_ctx(
    const uint8_t *blobPtr, size_t blobLen,
    int64_t laHandle,
    const uint8_t *msgPtr, size_t msgLen,
    uint8_t *sigOut, size_t sigCap,
    size_t *sigLenOut);

// Secure Enclave key agreement (hardware-backed P-256 ECDH). Same custody model as the signing
// keys: the Enclave holds the private scalar, the blob is an encrypted representation only that
// Enclave can restore, and the Diffie-Hellman runs inside the element — only the raw shared secret
// crosses back. No SecAccessControl variant exists: the user-authenticated SPI exposes no key
// agreement, so agreement keys carry the library's advisory gate only.

// Generates a P-256 key-agreement key inside the Secure Enclave. Outputs match
// bcks_secure_enclave_p256_generate (encrypted blob + uncompressed SEC1 public point).
int32_t bcks_secure_enclave_p256_ka_generate(
    uint8_t *blobOut, size_t blobCap, size_t *blobLenOut,
    uint8_t *pointOut, size_t pointCap, size_t *pointLenOut);

// Generates a Secure Enclave P-256 key-agreement key bound to user authentication via
// SecAccessControl (authReq: 1 = userPresence, 2 = biometryCurrentSet); the element then refuses an
// unauthenticated derive. Outputs match bcks_secure_enclave_p256_ka_generate; BCKS_ERR_AUTH when
// LocalAuthentication refuses the binding.
int32_t bcks_secure_enclave_p256_ka_generate_ac(
    int32_t authReq,
    uint8_t *blobOut, size_t blobCap, size_t *blobLenOut,
    uint8_t *pointOut, size_t pointCap, size_t *pointLenOut);

// Computes DH(enclaveKey, peer) authorizing through the LAContext behind laHandle (0 = no context:
// the OS drives any prompt itself, or refuses when it cannot). `peer` is the uncompressed SEC1 point
// (04 || X || Y), validated on-curve by CryptoKit. BCKS_ERR_PEER when the peer point is malformed /
// off-curve / rejected (one uniform code — no oracle), BCKS_ERR_INPUT when the blob is not
// restorable by this Enclave, BCKS_ERR_AUTH on a denied user authentication.
int32_t bcks_secure_enclave_p256_ka_agree_ctx(
    const uint8_t *blobPtr, size_t blobLen,
    int64_t laHandle,
    const uint8_t *peerPtr, size_t peerLen,
    uint8_t *secretOut, size_t secretCap,
    size_t *secretLenOut);

// Keychain persistence — durable generic-password items for the alias-addressable key store.
// `service` and `account` are NUL-terminated UTF-8 C strings (account == the caller's alias). The
// stored value is opaque store-owned bytes (the framed public point + Enclave restore blob) — never
// a private key: the Secure Enclave holds the private scalar, and the blob is an encrypted
// representation only that same Enclave can restore. Items are AfterFirstUnlock + ThisDeviceOnly:
// they never sync off-device, and once the device has been unlocked after boot they stay readable
// while it is locked, so background work can reach its keys.
//
// Every keychain call answers a keychain refusal with one of BCKS_ERR_LOCKED / INTERACTION / CANCELED /
// AUTH / DENIED / CORRUPT / RETRY / NO_KEYCHAIN / INTERNAL (see bcks_keychain_classify), never a bare failure.

// Stores dataPtr/dataLen under (service, account). BCKS_ERR_DUPLICATE when an item is already there;
// it is never replaced.
int32_t bcks_keychain_put(
    const char *service, const char *account,
    const uint8_t *dataPtr, size_t dataLen);

// Reads the item under (service, account) into out/outCap, writing its length to outLenOut. BCKS_OK
// when found, BCKS_ERR_INPUT when no such item exists, BCKS_ERR_BUFFER when out is too small.
int32_t bcks_keychain_get(
    const char *service, const char *account,
    uint8_t *out, size_t outCap, size_t *outLenOut);

// 1 if an item exists under (service, account), 0 if not, negative on a keychain failure.
int32_t bcks_keychain_contains(const char *service, const char *account);

// Deletes the item under (service, account). BCKS_OK if one was removed, BCKS_ERR_INPUT if none
// existed, negative on a keychain failure.
int32_t bcks_keychain_delete(const char *service, const char *account);

// Writes every account name under `service`, newline-separated UTF-8 (accounts are validated to a
// charset without '\n'), into out/outCap with the byte count in outLenOut. BCKS_OK (0 length when
// none). BCKS_ERR_BUFFER when out is too small, with the size the names need in outLenOut.
int32_t bcks_keychain_aliases(
    const char *service,
    uint8_t *out, size_t outCap, size_t *outLenOut);

// Moves the items of `service` still under the earlier protection class (WhenUnlockedThisDeviceOnly) to
// the current one; items under any other class are left as they are. BCKS_ERR_LOCKED while an earlier-class
// item is withheld because the device is locked. On macOS, whose file keychain keeps no class, always BCKS_OK
// without a keychain call.
int32_t bcks_keychain_migrate(const char *service);

// The BCKS status a keychain OSStatus classifies to (BCKS_OK for errSecSuccess, BCKS_ERR_INPUT for
// errSecItemNotFound). Exposed so the classification itself is testable.
int32_t bcks_keychain_classify(int32_t osStatus);

// Interactive user verification — probing (and remedying) the device's biometric / device-credential
// facility, for UserVerification.apple.kt. The probes create their own throwaway LAContext and never
// touch the registry behind bcks_la_context_create, so asking "may this app draw a Face ID button?"
// can never disturb an evaluated session context that is authorizing Secure Enclave signs.

// Probe results for bcks_la_biometric_availability. These are a SEPARATE space from the BCKS_ERR_*
// statuses above: they report device *state*, not call failure, so every real state is non-negative
// and only "this platform has no LocalAuthentication at all" is negative. BCKS_BIO_UNSUPPORTED
// therefore shares the numeric value of BCKS_ERR_INPUT — the two can never appear on the same return.
#define BCKS_BIO_READY 0            // key-capable biometry is enrolled and usable right now
#define BCKS_BIO_NOT_ENROLLED 1     // sensor present and usable, nothing enrolled
#define BCKS_BIO_PASSCODE_NOT_SET 2 // no device credential, so biometry cannot be enrolled at all
#define BCKS_BIO_NOT_AVAILABLE 3    // no sensor, or the app may not use it (disambiguate via biometryTypeOut)
#define BCKS_BIO_LOCKOUT 4          // locked out until the device credential is verified
#define BCKS_BIO_DISCONNECTED 5     // external biometric sensor currently disconnected (macOS only)
#define BCKS_BIO_NOT_PAIRED 6       // external biometric sensor present but not paired (macOS only)
#define BCKS_BIO_UNSUPPORTED (-1)   // no LocalAuthentication on this platform (tvOS)

// Probes key-capable biometry with a fresh, throwaway LAContext and returns a BCKS_BIO_* code.
// Non-prompting: nothing is put on screen. Writes the biometry type into biometryTypeOut on every
// path — 0 none, 1 Touch ID, 2 Face ID, 3 Optic ID — which is what distinguishes "no sensor" from
// "sensor present, this app may not use it" when BCKS_BIO_NOT_AVAILABLE is returned. watchOS has no
// discrete biometric policy (wrist detection is not biometry an app can name or gate a key on), so
// it reports BCKS_BIO_NOT_AVAILABLE with type 0.
int32_t bcks_la_biometric_availability(int32_t *biometryTypeOut);

// 1 when the device has a credential (passcode / PIN) the OS can verify, 0 when it does not or the
// probe failed for any other reason, -1 where LocalAuthentication does not exist (tvOS).
// Non-prompting.
int32_t bcks_la_device_credential_available(void);

// Drives the system DEVICE-CREDENTIAL prompt (passcode / PIN — never biometry) on the context behind
// `handle`, which carries the localized reason. A successful deviceOwnerAuthentication evaluation is
// what clears a biometry lockout, so this is the remedy for BCKS_BIO_LOCKOUT. BLOCKING — call off the
// main thread. BCKS_OK on success, BCKS_ERR_CANCELED when the prompt was dismissed, BCKS_ERR_AUTH on
// any other denial, BCKS_ERR_INPUT for an unknown handle.
int32_t bcks_la_unlock_with_credential(int64_t handle);

// Opens this app's own OS settings page so the user can re-grant biometry (iOS family only).
// Fire-and-forget: 1 means the launch was DISPATCHED, never that the page appeared or that the user
// changed anything — the caller re-probes afterwards regardless. Returns 0 where no such route
// exists: macOS publishes no supported per-app settings URL (so a permission-denied state there
// reports openAppSettings() == false), and watchOS / tvOS have none at all.
int32_t bcks_open_app_settings(void);

#endif // BUFFER_CRYPTO_CRYPTOKIT_SHIM_H

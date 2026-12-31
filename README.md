# LockMyFile (Android)

LockMyFile is an Android 9+ (API 28+) private file vault. The current build targets Android 16 / API 36 and packages ARM64 (arm64-v8a) only.

## Implemented vault features

- First-run vault setup with a password of at least 10 characters and password confirmation.
- Password-based 256-bit key derivation using PBKDF2-HMAC-SHA-256 with a per-vault random salt and 240,000 iterations.
- File contents encrypted using AES-256-GCM with a fresh 96-bit nonce for each file and a 128-bit authentication tag.
- File names, MIME types, sizes and timestamps stored as authenticated encrypted metadata.
- Import through Android's Storage Access Framework; no broad storage permission is requested.
- List vault entries, export/decrypt a selected file through the system document picker, and permanently remove an entry from the app's vault directory.
- Vault files are stored in the app-private files directory. Android application backup is disabled to avoid copying vault data through normal Android backup.

## Important security notes

The vault password is not recoverable. If it is lost, encrypted files cannot be decrypted. Keep a safe copy of the password. The app does not upload vault contents to a server. Decrypted exports are written to the destination selected by the user and are no longer protected by the vault after export. Deleting a file removes its encrypted app-private copy; flash storage wear-leveling means this is not a guaranteed forensic secure erase.

The encryption implementation verifies the GCM authentication tag into a private temporary file before releasing plaintext to the export destination. Do not treat this initial implementation as an independently audited security product.

## Build

Requirements: JDK 17, Android SDK 36 and Gradle 8.11.1.

```bash
gradle --no-daemon assembleDebug assembleRelease
```

GitHub Actions builds debug and release ARM64 APKs and uploads them as workflow artifacts.

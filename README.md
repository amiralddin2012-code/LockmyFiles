# LockMyFile (Android)

Android 9+ (API 28+) private file vault. The current build targets API 36 and packages ARM64 (arm64-v8a) only.

## Vault
- Password-based 256-bit key derivation using PBKDF2-HMAC-SHA-256 with a per-vault random salt and 240,000 iterations.
- File contents encrypted using AES-256-GCM with a fresh 96-bit nonce and a 128-bit authentication tag.
- File names, MIME types, sizes and timestamps stored as authenticated encrypted metadata.
- Import through Android Storage Access Framework; no broad storage permission is requested.
- List vault entries, export/decrypt a selected file through the system document picker, and remove encrypted entries.

## Full encrypted backup and restore
- Export the complete vault as one .lmfbackup file. The archive contains encrypted vault records and is additionally encrypted/authenticated as a whole with AES-256-GCM.
- Backup header carries the vault salt and password verifier, not the password or plaintext filenames.
- The Android document picker can expose internal storage, SD cards, USB OTG volumes and cloud document providers such as Google Drive, OneDrive and Dropbox when their provider apps are installed and signed in.
- Restore checks the backup password, authenticates the full archive, validates entry names and encrypted metadata, then restores encrypted vault records. A fresh installation can restore before creating a new vault.
- Restore into an already-configured vault is allowed only when its salt and verifier match the backup. A backup from another vault must be restored on a fresh app installation; unrelated vaults are not merged.
- The backup password is the original vault password. There is no password recovery.

The backup is encrypted before it is written to the selected destination. Temporary ZIP/encrypted files are created inside the app-private vault directory and removed afterward. Cloud availability depends on the installed Android document-provider app and network. This version provides manual user-selected backup/restore; automatic scheduled cloud sync is not implemented.

## Screen capture protection
The app sets Android FLAG_SECURE to block ordinary screenshots, screen recording and task-switcher previews while its window is visible. Privileged OEM tools and external cameras are outside the app's control.

## Uninstall protection limitation
Android does not let an ordinary consumer app make itself impossible to uninstall. setUninstallBlocked is called only when the app is provisioned as Device Owner by an authorized administrator. Without that management enrollment, users and the operating system can uninstall normally.

## Security notes
The vault password is not recoverable. If lost, encrypted files and backups cannot be decrypted. Individual file exports are plaintext at the destination selected by the user and are no longer protected by the vault. Deletion is not guaranteed forensic secure erase on flash storage.

The encryption implementation has not been independently audited. Test backups and restores before relying on them as the only copy.

## Build
Requirements: JDK 17, Android SDK 36 and Gradle 8.11.1.

    gradle --no-daemon assembleDebug assembleRelease

GitHub Actions builds debug and release ARM64 APKs and uploads them as workflow artifacts.
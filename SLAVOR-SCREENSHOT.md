# Kinetica DEV – screenshot paste (Slavor test)

Based on upstream Kinetica 3.3.0, GPL-3.0-or-later. The input and prediction engines are unchanged.

- The new optional **Paste image** shortcut is in Suggestion bar → Shortcuts in the suggestion bar. Move it near the top so it fits. The usual Paste action remains unchanged.
- The explicit image shortcut first reads an image URI already in the system clipboard. Otherwise it reads the newest screenshot from a user-selected Screenshots directory, only if its modification timestamp is within the last 10 seconds at the time of tapping. Missing, future or older timestamps are rejected. Images previously staged by this keyboard are not read back from its own clipboard provider; a new action checks the folder again. A deliberately copied external clipboard image can still be pasted regardless of age. If no fresh screenshot exists, nothing is attached. The first run without a clipboard image opens the Android folder picker. Select the actual Screenshots folder, return to the editor and tap the image button again.
- A successfully delivered image is not inserted repeatedly. The keyboard retains only the last accepted folder capture ID and last clipboard/folder content fingerprints in private preferences. A new file has a new capture ID, while duplicate clipboard content is refused. Repeating an image across the two sources is also refused; if the old clipboard image was already used, a fresh new screenshot may be selected instead. A failed editor delivery does not consume an image. Android reports acceptance, not whether the receiving app ultimately displays the attachment.
- Only that folder is granted; no broad media access or network permission has been added.
- An image is staged in private cache and passed to the current editor via Android rich content when the editor advertises support. If not, it is copied to the system clipboard and a Paste request is made. The latter can replace the clipboard. Neither route presses Send. The cache prunes files older than 24 hours on the next image staging.
- An app may reject rich content or clipboard images. Real-device verification is required. Private/password and raw editors are excluded.

This is an experimental modification, not a published upstream release.
Build with `./gradlew assembleDebug`. Debug installs next to the original app as Kinetica DEV.

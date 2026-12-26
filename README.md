# litPDF

A light, fast PDF app for Android 10 and newer.

**[Download litPDF.apk](https://github.com/AB0x/litpdf/releases/latest/download/litPDF.apk)**

- **Read**: smooth scrolling, sharp zoom to 24x, page jump, night colours, search, select and copy text (search and select need Android 15; editing does not)
- **Files**: recent list and every PDF on the phone; search, sort, share, rename, move, duplicate, delete
- **Edit**: tap words on the page and type; add text and pictures, copy a picture or part of one, pen, highlight, cover; rotate, delete and extract pages
- **Export**: save as, reduce size (shows the current dpi, pick a target and see the new size first), turn text pages into image pages, pages as JPG or PNG
- **From other apps**: litPDF is a printer, so Excel, Word or a browser can print straight to a PDF; the Share menu turns pictures and text into PDFs and merges several PDFs
- **Screenshot**: drag a box on the page and it is drawn again in high resolution

## How it stays light

No libraries. Pages are drawn by the PDF engine already in Android. Editing and saving use `core/Pdf.java`, a small PDF reader and writer made for this app. The app has no internet permission.

## Building and testing

`./gradlew assembleRelease`. GitHub Actions builds every push; `main` publishes the release.

- `test/check.py` rewrites a folder of PDFs and compares every rendered page with the original
- `test/lines.py` reads and erases a line of text in each PDF and checks the result
- `test/device.py` drives the app on an emulator and records timings and screenshots

The signing key in `app/sideload.jks` is public, so that every build installs over the last. Use a private key for a store release.

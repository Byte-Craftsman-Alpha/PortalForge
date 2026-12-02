# Contributing to PortalForge

[← Back to README](README.md)

Contributions, bug reports, and improvements are welcome!

## Development Setup

1. **Fork & Clone** the repository:
   ```bash
   git clone https://github.com/Byte-Craftsman-Alpha/PortalForge.git
   cd PortalForge
   ```
2. **Install dependencies** (Node.js 22+ recommended):
   ```bash
   npm ci --legacy-peer-deps
   ```
3. **Verify baseline checks:**
   ```bash
   npm test
   npm run typecheck
   ```
4. **Run native JVM tests** (JDK 17 + Android prebuild or Gradle 9.3.1):
   ```bash
   npx expo prebuild -p android --no-install
   ./android/gradlew -p tools/native-test verifyAll
   ```

## Documentation Website Check

Before submitting documentation edits, verify that all Markdown pages compile cleanly and contain zero broken internal links:

```bash
python3 scripts/build_pages.py --check
```

## Pull Request Guidelines

- Keep TypeScript (`lib/model.ts`) and Kotlin (`GuestServer.kt`) policy rules and PBKDF2 behavior strictly aligned.
- Never commit `.jks`, `.keystore`, `.apk`, or private credentials.
- Add or update tests in `tests/model.test.mjs` or `tools/native-test/` for behavioral changes.
- Ensure `npm test`, `npm run typecheck`, `verifyAll`, and `scripts/build_pages.py --check` all pass.

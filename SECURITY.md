# Security Policy

## Report a vulnerability privately

Please do not disclose a security vulnerability in a public issue. Use this
repository's **Security → Advisories → Report a vulnerability** (GitHub private
vulnerability reporting) so maintainers can investigate before disclosure.

Include the affected Repdf version, Android/device details, reproduction steps
and the smallest non-sensitive PDF or input needed to reproduce the issue. Do
not attach private documents, passwords, signing keys or other credentials.

## Scope and handling

- Supported release line: **0.2.x**.
- Repdf processes PDFs on-device and does not declare Android network
  permission. A malicious PDF exploiting MuPDF or a bundled parser is in scope;
  so is a crash, arbitrary code execution, unintended file access or local
  cache disclosure.
- Signing key compromise and dependency vulnerabilities are handled by the
  maintainer outside public issues.
- Reports are validated against the current `main` and, when practical, the
  latest tagged release. Fixes and disclosure timing depend on severity and
  whether the issue is in Repdf code, MuPDF, ML Kit or another third party.

Never commit a production `.p12` keystore, its password, a GitHub token or
decoded Actions secrets. Release credentials are supplied only through
GitHub Actions Secrets; the signing procedure is documented in
[docs/RELEASING.md](docs/RELEASING.md).

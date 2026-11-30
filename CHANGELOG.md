# Changelog

English · [中文](CHANGELOG-ZH.md)

This project follows Semantic Versioning. Only released capabilities are recorded here; see [README](README.md) for what comes next.

## v0.2.0 — Faster setup and a platform overview (2026-11-30)

### Highlights

- **Model capability profiles**: a built-in baseline for mainstream models ships with the server. Browse profiles in the console and filter by vendor or purpose; deployments can override or extend the baseline through a provider SPI without touching community code.
- **One-click virtual models**: the scenario wizard turns a purpose (for example, customer support) into a model pool and routing rules. Preview the generated configuration, apply it, and use the result for real calls.
- **Platform overview**: a new top-level Overview page brings together platform metrics, 30-day trends, model top-5 and monthly usage rankings by user, department and tenant (tenant amounts in the Enterprise Edition). Service status and platform health checks moved to the bottom of the page, and the exception card now opens a detail dialog backed by real exception events.
- **Tenant-safe API keys**: platform credentials live in one shared configuration row while tenant ownership stays on each key, so tenant keys no longer disappear after the 60-second cache refresh. Cross-tenant access stays filtered in the application layer.

### Under the hood

- Capability and scenario data are bundled as JSON in the jar; no new business table. The V1 baseline keeps its v0.1.0 checksum, and only `V3__audit_event_type_whitelist.sql` is added as an incremental migration to fix the audit event whitelist.
- Compatibility extensions use default SPI methods; the enterprise SPI version remains v3.
- Pre-release checks: 4,883 backend tests passed in the last full run, with frontend type-check, lint and unit tests green.

## v0.1.0 — First public release (2026-11-17)

The first official release of Trunkline. It brings local and cloud models together behind a single gateway, with a ready-to-use management console, security controls, and usage statistics out of the box. Anyone can download an installer, unzip and double-click — no Java or Docker installation required.

### Highlights

- **One gateway for every model**: manage local models (Ollama, vLLM, GPUStack, Xinference, LocalAI) and cloud models in one place, with templates for 13 common providers and custom adapters for any OpenAI-compatible endpoint.
- **More than chat**: besides text generation, support embeddings, reranking, speech, and images.
- **Reliable by design**: automatic failover, per-request retries, rate limiting, and condition-based routing.
- **Secure and controllable**: account plus API-key credentials, role-based permissions, sensitive-data masking, and full call audit trails.
- **Usage at a glance**: per-model token usage, plus visual dashboards for success rate and latency.
- **A console that makes sense**: a three-part interface with light/dark themes and English/Chinese bilingual support.

### Security and privacy

- No built-in default administrator account — create one on first launch through a three-step wizard, avoiding weak default passwords.
- The API accepts a dedicated token header only; unregistered endpoints are denied by default.
- Sensitive content in call records is masked automatically, and the built-in documentation is visible to administrators only.

### User experience

- Ready-to-run installers for Windows, macOS, and Linux, with the runtime bundled — no Java or Docker needed.
- 38 built-in help articles for non-technical users, in English and Chinese; a three-step wizard gets you started.
- Data stays local by default, so you can try it fully offline.

### Changes from the upstream project

This release is forked from the open-source project JAiRouter, with the following Trunkline-specific changes:

- Default database, image name, and documentation branding unified under Trunkline.
- Legacy compatibility and migration logic removed for a simpler configuration.

### Under the hood

- More accurate metering: every call's token usage is fully recorded; unpriced models are flagged separately instead of being counted as zero. Unit prices, bills, and billing are available in the Enterprise Edition.
- More robust deployment: a single, checksum-verified database baseline, with more reliable cross-replica event notifications and isolation checks.
- Quality you can count on: all 4,733 backend tests pass, with both frontend and backend covered by continuous integration.
- The open-source edition keeps only free, foundational capabilities; enterprise features (such as unit-price management, billing, SSO, multi-tenancy, and audit evidence) are provided separately in the commercial edition.

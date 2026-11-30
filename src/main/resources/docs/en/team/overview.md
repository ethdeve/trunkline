# Platform Overview

> The first screen for platform super admins: is the platform healthy, how much is used across the deployment, what looks wrong.

## Who can see this page

Only **platform super admins** (accounts with the built-in ADMIN role that are not linked to any tenant) can see this page. Tenant-level admins and other roles see no menu entry, and the APIs behind it are restricted as well — the overview aggregates cross-tenant data for the whole deployment, which is a company-level operational view.

## What this page is for

This is the first page a platform super admin sees when opening the console. It answers three questions in one screen: is **this deployment as a whole** healthy right now, how much has been used across the platform this month, and what looks wrong. All numbers are cross-tenant global aggregates from real call records and runtime status. They are intentionally a different scope from the "Team Usage" page (which shows data inside one tenant), so the numbers won't match — that is expected.

## When to use it

- A quick morning check on overall platform health and recent exceptions
- See this month's call count, success rate, token usage, and active members across the whole platform
- Spot platform-level problems early: provider issues, unhealthy instances, open circuit breakers, exception spikes
- Jump from the overview straight to the detail page that needs action

## What's on this page

| What you see | What it means |
| --- | --- |
| Calls / Success Rate / Tokens / Active Members | Four cards for this month's platform-wide usage, each with a month-over-month comparison; shows "Last month —" when last month has no data. Active members counts distinct users with calls this month. Success-rate footnote: success + failure ≤ total (success and failure rates may not add up to 100%) |
| Gateway Health | Green dot = healthy, red = unhealthy; the summary shows key health items, with failures in red |
| Provider Connections | How many providers are connected; "connection issues" means an instance's network probe failed, not a wrong API key; "disabled" means manually turned off |
| Models & Instances | How many models and instances are connected; click to open the provider console |
| Model Circuit Breaker | Counts of instances currently OPEN / HALF_OPEN / CLOSED, from live breaker state; click to open Status Monitor for details. Instances that have never been called don't appear in breaker stats |
| Recent Exceptions | Exception count and latest summary in the last 24 hours; click to see failed calls only |
| Quota Ledger | Green "Enabled" means configured limits are enforced; yellow "Disabled" means limits won't be enforced |
| Platform Health Check | Five checks: provider issues, unhealthy instances, open breakers, exception spikes (last-24h exceptions exceed 2× the previous 24h and at least 5), and global failed calls. Problems are listed with direct links to fix them; when everything passes it shows "All healthy" |
| 30-day Usage Trend | Daily calls and token consumption as a line chart (days without usage are padded with zero, so the axis is continuous) |
| Top 5 Virtual Models / By Service Type | Where usage concentrates, as a bar chart and a pie chart; click to open Team Usage |

## If something looks wrong

- A card shows "—": that data source is temporarily unavailable; other cards are unaffected. Refresh to retry.
- "N with connection issues": an instance's network probe failed (host:port unreachable). Check whether the upstream service is online. A wrong API key won't change this number.
- "Quota ledger disabled": configured limits won't actually block requests; enable the quota ledger first.
- Month-over-month shows "Last month —": last month had no usage data, so no percentage is calculated.
- Numbers don't match Team Usage: **the two pages use different scopes on purpose** — the overview aggregates across all tenants, Team Usage shows data inside your currently selected tenant. They are not meant to be cross-checked.
- Circuit breaker counts are 0: that doesn't mean there are no instances — only that none is currently OPEN or HALF_OPEN. Details live in Status Monitor.
- Health check shows "All healthy": all five checks passed, no platform-level issues need immediate attention.

## Still need help

If the platform health check keeps reporting issues or the overview numbers don't refresh for a long time, contact your system administrator with the name of the affected card and a screenshot.

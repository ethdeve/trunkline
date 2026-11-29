# Platform Overview

> The first screen for operators and admins: is the platform healthy, how much is used, what needs attention.

## What this page is for

This is the first page operators and admins see when opening the console. It answers three questions in one screen: is the platform healthy right now, how much has been used this month, and what needs my attention. All numbers come from real call records and runtime status, using the same metrics as the "Team Usage" page, so they can be cross-checked.

## When to use it

- A quick morning check on platform health and recent exceptions
- See this month's call count, success rate, token usage, and active members
- Find keys expiring soon, never used, or nearing their quota
- Jump from the overview straight to the detail page that needs action

## What's on this page

| What you see | What it means |
| --- | --- |
| Calls / Success Rate / Tokens / Active Members | Four cards for this month's overall usage, each with a month-over-month comparison; shows "Last month —" when last month has no data |
| Gateway Health | Green dot = healthy, red = unhealthy; the summary shows key health items, with failures in red |
| Provider Connections | How many providers are connected; "connection issues" means an instance's network probe failed, not a wrong API key; "disabled" means manually turned off |
| Models & Instances | How many models and instances are connected; click to open the provider console |
| Model Circuit Breaker | Placeholder card; breaker details live in the provider console |
| Recent Exceptions | Exception count and latest summary in the last 24 hours; click to see failed calls only |
| Quota Ledger | Green "Enabled" means configured limits are enforced; yellow "Disabled" means limits won't be enforced |
| Needs Your Attention | To-do list: expiring keys, unused keys, quotas near limit, failed calls, and members with usage but no department |
| Top 5 Virtual Models / By Service Type | Where usage concentrates, as a bar chart and a pie chart; click to open Team Usage |
| Technical Metrics (usually skip) | Collapsible section with JVM memory / HTTP / auth failures / audit events, only needed when investigating issues |

## If something looks wrong

- A card shows "—": that data source is temporarily unavailable; other cards are unaffected. Refresh to retry.
- "N with connection issues": an instance's network probe failed (host:port unreachable). Check whether the upstream service is online. A wrong API key won't change this number.
- "Quota ledger disabled": configured limits won't actually block requests; enable the quota ledger first.
- Month-over-month shows "Last month —": last month had no usage data, so no percentage is calculated.
- Numbers don't match Team Usage: make sure both use the "company-wide" scope and the same month. In the community edition, "company-wide" means within the currently selected tenant, not a cross-tenant total.

## Still need help

If the health check stays unhealthy or the overview numbers don't refresh for a long time, contact your system administrator with the name of the affected card and a screenshot.

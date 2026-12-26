# Habit Beads Portrait Roadmap Options

This document captures candidate next steps for the portrait app. Milestone 9 includes the owner-requested widget scope below. Other options remain proposals.

## Table and tracker polish

- Add smooth vertical scrolling inside the tracker area so users can add many habits without pushing controls off screen.
- Keep horizontal and vertical table scrolling predictable without sticky headers or sticky columns.
- Add subtle scroll indicators only if phone testing shows users need them.
- Consider a stronger current-day anchor so portrait opens near today while still allowing review of older days.

## Milestone 9 · Android home-screen widgets

Plan this work after milestone 8 reversible recovery and before release, alongside physical phone QA. The portrait roadmap still has ten milestones. The current manifest registers only the launcher. Existing widget source is dormant and needs a fresh integration review.

### What the owner can do

- Choose a habit for a compact widget. See today's bead count and tap once to log one more bead. Each accepted tap adds one up to the existing daily cap of nine.
- Configure a larger widget with selected habits, today's counts and rolling seven-day progress. Repeated beads on one local date count as one active day. Show optional goals only where configured. Keep habit selection and order independent for each widget instance.
- Open the tracker for details and corrections. Offer a privacy-conscious configuration with a preview of what other people can see. Keep notes and detailed history off the home screen. Do not expose names before explicit selection or while a widget needs reconnection.
- Resize across common launcher grids and honor the chosen theme. Use readable text, adequate contrast, accessible tap sizes, and TalkBack labels that identify the habit, action and current count. Avoid relying on color alone.

### Storage and refresh requirements

- Route each tap through the verified process-exclusive owner and serialized tracker command path. Validate the widget instance, durable generation and activation epoch, selected active habit and current local entitlement at execution. Do not persist a process-session token across restart. Refresh that token only after validating the durable binding. Never infer identity from a habit name or recycled row ID.
- Refuse writes on stale or restored mappings, unavailable ownership, missing habits, inaccessible data or recovery in progress. Show a safe reconnect action. Never switch generations, replay failed taps, seed defaults or grant access from widget configuration. Contain intents to the intended instance and validate all action parameters.
- Refresh the app and all affected widgets from committed local state after logging, edits, archive, goal or theme changes, reset, recovery, undo, reboot and local day or time-zone changes. Clear stale private content immediately. Include no widget bindings in portable backup files.

### Acceptance on disposable devices

- Compare rapid taps from one widget, several widgets and the app against Room after cold restart. Confirm cap, distinct-day totals and midnight behavior.
- Exercise process death, lock contention, reboot, launcher resize, deletion, widget ID remapping on restore, access changes, recovery and undo with colliding habit IDs. Require no write into the wrong tracker or hidden repeat on reconnect.
- Verify offline operation, privacy after restore and removal, TalkBack, enlarged text and each theme on emulator and physical hardware. Ship only after signed-update and phone QA.

### Reminder path

- Add an optional gentle reminder notification after widgets are stable.
- Keep reminders quiet and user-controlled.
- Avoid nagging patterns that make the app feel stressful.

## Monetization options

### Recommended model

- Free app with the core daily habit loop intact.
- One-time Pro upgrade for richer customization and power-user features.
- Avoid subscriptions unless cloud sync, AI coaching, or ongoing server-backed features are added.

### Free tier candidates

- Local-first tracking.
- A limited but useful number of habits.
- Core portrait and landscape tracker.
- Basic themes.
- Widget access remains subject to the existing entitlement policy pending a separate product decision.

### Pro tier candidates

- Unlimited habits.
- Custom themes, calmer palette packs, and habit color sets.
- Habit icons or initials.
- Export and backup.
- Optional app lock or privacy mode.

### Pricing ideas

- Pro one-time upgrade around $4.99.
- Optional supporter upgrade around $9.99 for extra themes or to support development.

## Product principles

- Do not paywall the core daily logging loop.
- Keep the app local-first unless cloud features are intentionally added.
- Make Pro feel like an upgrade for users who already trust the app, not a restriction.
- Prefer calm, low-pressure habit support over aggressive streak or reminder mechanics.

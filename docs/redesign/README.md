# AI Launcher | Design audit and interaction proposal

**Make Ask AI feel like a utility you summon.** Keep the launcher visible until someone starts reading. Use glass for the controls that float above it, then give each answer a quiet, stable background. Apply the same hierarchy to long presses and Settings.

[Open the interactive study](index.html) in a browser, or [view the three screens](preview.png). Try **Lock layout**, pick a second model, send the Lisbon prompt, then open Calendar's **More actions**. **Solid** previews reduced transparency. Reset restores the examples.

![Proposed Settings, Ask AI and Calendar menu](preview.png)

This is a source and design review of Android app 4.1 at `6b2caa5`, using the [existing home screenshot](../home.png). The rendered screens are proposals. The audit identifies likely friction, without claiming measured usability or device performance. The browser study simulates selected interactions, with sample models, replies, files and dictation. It does not change the launcher. The production flows below cover more states than the demo.

## What to change first

| Priority | Evidence in the current app | Design consequence | Change |
| --- | --- | --- | --- |
| 1 | [AiPanel.kt](../../app/src/main/java/app/tiffin/launcher/AiPanel.kt#L501) builds six conditional sections. Without a connection, a provider list and an introduction take the lead. The composer stays at the bottom. | The user must distinguish asking a question from browsing, choosing a provider or reading news. | Lead with a ready-to-type field. Put past chats behind History, reading behind More and setup inside the destination picker. |
| 1 | [HomeActivity.kt](../../app/src/main/java/app/tiffin/launcher/HomeActivity.kt#L2705) can supply Remove, Widgets, Beside, Hide and Uninstall together. [GlassMenu](../../app/src/main/java/app/tiffin/launcher/Menu.kt#L102) puts tile actions before shortcut rows, with 11.5sp, single-line labels. | A reversible layout change sits beside an app-level removal. Five labels can compete for about 52dp each. | Promote app shortcuts. Keep size selection in reach. Isolate Uninstall in a second view. |
| 1 | [Page.kt](../../app/src/main/java/app/tiffin/launcher/Page.kt#L129) uses 38dp stepper buttons. [AiPanel.kt](../../app/src/main/java/app/tiffin/launcher/AiPanel.kt#L162) gives icon buttons 42dp, and Send is 40dp. [AiViews.kt](../../app/src/main/java/app/tiffin/launcher/AiViews.kt#L170) uses 40 by 42dp answer controls. | Precise tapping is required on frequent actions. | Keep glyphs small and expand each interactive frame to at least 48 by 48dp. Give each adjacent control its own non-overlapping target. |
| 2 | [SettingsActivity.kt](../../app/src/main/java/app/tiffin/launcher/SettingsActivity.kt#L40) puts Search bar and App drawer inside More, next to currencies. [Flavor.kt](../../app/src/main/java/app/tiffin/launcher/Flavor.kt#L55) appends four more groups. Weather and city live apart. | Users need to remember where a preference was added. | Replace the long root with a searchable directory and show current values beside destinations. |
| 3 | [Glass.kt](../../app/src/main/java/app/tiffin/launcher/Glass.kt#L19) already has wallpaper-aware fills, a sheen and a rim. Strong glass suppresses the sheen and its default dark fill is about 94% opaque. [HomeActivity.veil](../../app/src/main/java/app/tiffin/launcher/HomeActivity.kt#L2482) already blurs the content behind menus to 16dp. | More blur alone would leave the menu looking nearly opaque. | Start by tuning tint, edge and scrim together. Keep the selected tile sharp. Compare the result against the existing 16dp blur before increasing it. |

## Ask AI

Borrow the speed and focus of a macOS command palette. Keep Android's launcher gestures, system keyboard, Back behavior, provider routing and home cards. Use **Ask AI** in sentence case. Leave the launcher's dot-matrix face on the clock.

| State | Visible content and behavior |
| --- | --- |
| Open | Swipe left beyond the last page to reveal the utility without summoning the keyboard. An explicit Ask AI button focuses the field after the transition. A voice shortcut goes straight to dictation. Resume an active conversation when returning by swipe. |
| Ready | Keep History and More in opposite top corners. Center one 28dp-radius composer with a 20sp prompt. Under it, show at most two user-pinned prompts. A tap inserts editable text. Hide this area when empty. Move saved prompts, news, usage and service setup to destinations with names. |
| Compose | Use one tool row with Add, model name, microphone and Send. Add opens Photos, Files, Paste, Saved prompts and Web search. Show a labelled Web on indicator while active, including if it was enabled in Settings. Disclose possible extra cost. Keep Send disabled until there is text or a ready attachment. |
| Keyboard | Move the same field just above the keyboard with the inset animation. Collapse the large mark and shortcuts before the input runs out of room. Grow to seven lines or the available height, then scroll internally. Keep the caret, attachments and model selection through rotation or unfolding. |
| Dictate | Show who receives audio before first use. Show live words with Stop and Cancel. Return the transcript to the field for review. Keep the original available if a model tidies it. Never send on a pause. |
| Send | Move the field to the bottom, replace the large heading with a compact chat title, and bring up a nearly opaque reading surface. Send becomes Stop in the same hit area. Stream text without repeatedly announcing each token or pulling a reader back to the end. |
| Answer | Show model, sources when present and actual cost or plan status. Keep Copy and Keep on Home visible. Put Share, Branch and Retry in More. Keep on Home opens an editable card preview, then Add and Undo. A failed request preserves the question and offers Retry or Change model. |
| Back | Dismiss the top sheet, then the keyboard, then leave the panel. Return to the same home page. Keep an unsent draft in memory unless explicitly discarded. Preserve the existing Save chats choice. |

**Destination matters.** With no connected service, offer **Choose an app** and **Connect a service** alongside the usable field. Once chosen, say **Open in [app]** before handing off. For a provider web sheet, show **Open [service] in sheet** and disable local attachments with a short explanation. For connected models, the picker retains search, favorites and selection of up to six. Show the count and selected names before sending to multiple providers. Explain that each receives the question and attachments. Offer Continue with this and Combine after replies. Before combining, name the model that will receive the other answers.

**Make the launcher distinction explicit.** “Plan a weekend in Lisbon” in Ask AI creates a conversation. “Make a packing list” in Create with AI previews a home card. A blank-space long press opens the latter. Only an explicit Add places anything on Home.

**Wide screens.** Keep the existing [history pane and answer columns](../../app/src/main/java/app/tiffin/launcher/AiPanel.kt#L174). Cap the idle field at 600dp. Reserve the 256dp history pane only if the remaining reading area is comfortable. Prefer stacked replies when each would be under 320dp wide. Keep text, controls and focus on one side of a separating hinge.

## Settings

Use a large title, one search field, three section labels and grouped lists. Reserve a single colored icon for each destination, a muted value for state and a chevron for navigation. A switch changes a setting immediately. Never put a chevron on the same switch row.

| Section | Destinations | Detail examples |
| --- | --- | --- |
| Launcher | Home screen, Wallpaper & icons, App drawer, Search bar, Quick action | Layout and tile counts, layout lock, greeting, Create with AI, conditional unfolded controls, shelves, hidden apps, work hours, tap action |
| Intelligence & feeds | Ask AI, At a glance, News | Services, model defaults, dictation, usage, saved chats, AI reading, city, air quality, currencies, Discover and topics |
| System | Permissions, Sync & backup, About | Granted count, Google Drive sync, local backup and restore, version |

- **Find a buried setting.** Type “lock” to get Lock layout with Home screen as its parent. Tap to open the detail page and briefly highlight the control. Back restores the query, scroll and focus. Include old labels and synonyms such as “Beside” and “split screen”. Index only destinations available on this device and profile.
- **Change layout.** Home screen opens with a By use / My own selector. Show count steppers only in By use. Explain what will happen to manually placed tiles before changing modes. Capture the previous arrangement for Undo. Keep Lock layout visible in both modes.
- **Edit appearance.** Start from the existing Wallpaper studio preview and add wallpaper color, themed icons and Reduce transparency. Keep the user's wallpaper out of dense settings lists. On large screens show a selected category beside its details when both fit.
- **Keep detail helpful.** Use 16sp labels, 14sp values, 56dp minimum rows, 16dp page margins and 20-22dp list corners. Expand rows for wrapped text. Reserve descriptions for side effects, permissions or a setting whose meaning is unclear.

## Long presses

**Calendar on Home.** Hold still for the system timeout. Give one haptic tick, lift the tile, dim its neighbors and open the menu 12dp away. Show Calendar with App info, New event with a separate Pin button, the size strip, Widgets, More actions and Remove from Home. Show a maximum of two shortcuts when space allows. Put additional shortcuts under All shortcuts. Keep the existing drag-out behavior and Pin alternative.

- Keep Small, Medium, Big and By use as diagrams with labels. Offer By use only for a usage-ranked app. Keep direct edge resizing. Switching size commits once, closes the menu and exposes Undo. Replace the strip and mutating commands with Unlock layout when locked.
- More actions replaces the menu contents in place. Include Split screen, Notification settings where supported, Icon and name and Hide app. A divider separates **Uninstall…** in red. Only eligible apps get it. Preserve Android confirmation and the correct user profile. Back returns to the primary menu.
- **Remove from Home** leaves the app installed and in the drawer. **Hide app** explains where to restore it and offers Undo. Never place these two actions beside Uninstall in an icon grid.
- In the drawer, lead with Add to Home and Move to shelf. In the dock, use Replace and Remove from dock. For folders, cards, widgets and stacks, lead with their own verbs, such as Rename, Edit or Configure. Keep removal scoped to the selected object.
- **Empty space.** Replace the current [12-tile sheet](../../app/src/main/java/app/tiffin/launcher/HomeActivity.kt#L2266) with Create with AI, Widgets, Add, Wallpaper and icons, Pages, Lock layout and Launcher settings. Add contains app, folder and card choices. Put Undo, Redo and bulk removal in the page editor. Keep the immediate Undo snackbar after edits. Hide unavailable edits while locked.
- Keep [current anchor placement](../../app/src/main/java/app/tiffin/launcher/HomeActivity.kt#L2542), including keyboard clearance and side placement on wide screens. Clamp width to the smaller of 316dp and usable pane width minus 24dp. If it cannot fit without covering the target, shorten the shortcut list first, then offer a scrollable bottom sheet. Transfer to drag when movement crosses the gesture threshold. Dismiss on outside tap or Back and restore accessibility focus to the source.

## Color and material

Use the existing midnight background and powder blue accent as the starting point. Let wallpaper hue affect the glass tint and selected control only after checking contrast. Keep danger colors and reading text stable. Apple recommends reserving Liquid Glass for controls and navigation above the content. [Apple materials guidance](https://developer.apple.com/design/human-interface-guidelines/materials) and [Meet Liquid Glass](https://developer.apple.com/videos/play/wwdc2025/219/) explain that hierarchy.

| Role | Midnight | Daylight |
| --- | --- | --- |
| Page | `#0D1119` | `#F1F4FA` |
| Settings group | `#1B2230` | `#FFFFFF` |
| Main text | `#F7F9FF` | `#101828` |
| Secondary text | `#BCC6D9` | `#46546A` |
| Accent / text on accent | `#A9CBFF` / `#0D1B30` | `#1455B5` / `#FFFFFF` |
| Destructive action | `#FFABA6` | `#AB2323` |
| Floating tint | `#141D30` at 78% | `#F7F9FF` at 88% |
| Opaque fallback | `#1C2536` | `#F7F9FF` |

**Layer order.** Behind a menu, blur the launcher content once and apply a navy scrim around 36%. Keep the lifted tile above the scrim. Draw one tinted panel with a 1px inside rim, a soft upper-left highlight and a low shadow. Use flat selection fills inside. Avoid blurring text or the entire menu itself. For Ask AI, sample the wallpaper or use a static tonal background instead of exposing readable home labels behind the field. The study uses an original illustrative wallpaper.

**Contrast.** Calculated against opaque group fills, main and secondary text reach 15.13:1 and 9.27:1 in Midnight, 17.75:1 and 7.67:1 in Daylight. These are token calculations only. Sample final composites under text and icons over white, black, saturated and detailed wallpaper. Target at least 4.5:1 for ordinary text and 3:1 for large text and essential icons. Increase tint opacity until it passes, then use the opaque fallback if uncertain. Respect Reduce transparency, reduced motion and larger type independently. [Android accessibility guidance](https://developer.android.com/guide/topics/ui/accessibility/apps) covers text and touch targets.

## Motion and delivery

| Transition | Proposed timing | Behavior |
| --- | --- | --- |
| Menu | 220ms open, 140ms close | From the anchor, scale 0.92 to 1 and fade as a single panel. Replace the current 0.70 start and per-group stagger. Keep the foreground sharp. |
| Empty-space sheet | 260ms | Travel 24dp from the bottom and fade. Allow interruption. |
| Ask AI | 260ms | Move the field into the conversation. Follow the keyboard's own animation when visible. Preserve the finger-driven [SidePanel](../../app/src/main/java/app/tiffin/launcher/SidePanel.kt) settle. |
| Settings | 200ms | Crossfade details with 12dp of directional movement. Preserve search state on Back. |
| Reduced motion | 0-100ms | Skip scaling, overshoot, stagger and blur ramps. Use an immediate state change when animation is disabled. |

Use a decelerating curve `(0.2, 0, 0, 1)` for entry. Avoid an independent animation for every row. Treat all timings, geometry and opacities as design starting points.

1. **Shared components.** Add named surfaces and contrast-safe foregrounds to Look and GlassPainter. Keep home tile styling separate. Extend PageActivity for grouped navigation, search and 48dp hit frames. Keep the current Kotlin Views architecture.
2. **Vertical slice.** Prototype the empty and streaming states in AiPanel, reusing the same EditText, model picker and existing run lifecycle. Test no service, sheet handoff, attachments, interrupted streaming, a failed model and a long draft. Avoid fetching reading content until its destination is opened.
3. **Context menus.** Add explicit primary, secondary and destructive groups to MenuEntry. Migrate home, drawer and dock together. Reuse the existing blur target, focus isolation, shortcut drag, lock checks and Undo. Profile frame times when opening over widgets. If blur misses the device's frame budget, use a fixed effect with an animated scrim or the opaque fallback.
4. **Validate on device.** Compare present and proposed flows on a narrow phone and unfolded device, with TalkBack, 200% font scale, RTL, gesture navigation, a work profile and reduced motion. Verify that someone can find Lock layout, pin a shortcut, remove a tile without opening uninstall, identify each prompt recipient and return to a draft. Measure wrong taps, time to first input and task completion before rollout.

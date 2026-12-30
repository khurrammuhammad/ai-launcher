# AI Watch, for developers

AI Watch looks at something on the web from time to time and tells the user when it matters. This page explains how it is put together and how to add another source.

## The parts

| File | What it does |
|---|---|
| `Watch.kt` | The data: what the user set up (`Watch`, `Rule`, `WatchSpan`) and what was seen (`WatchState`, `Seen`, `Find`, `WatchNews`) |
| `WatchSay.kt` | Turns a sentence into a `Watch` on the phone. It can also ask the user's own AI service, and takes over only values that fit |
| `WatchSource.kt` | One small object per kind: which address to fetch and how to read the answer |
| `WatchNet.kt` | The only way to the web. Checks addresses, follows redirects by hand, limits size and time |
| `WatchRead.kt` | Reads prices, feeds and pages. Never guesses |
| `WatchJudge.kt` | Decides what is news, how a watch is doing and when to look again. No Android and no network in it |
| `Watches.kt` | The list of watches, what cards need in memory, and `watch.db` |
| `WatchRun.kt` | Looks at everything that is due in one round and plans the next one |
| `WatchTell.kt` | Notifications, summaries, quiet hours |
| `WatchWords.kt` | Everything AI Watch says |
| `WatchActivity.kt`, `WatchSetActivity.kt`, `WatchSettingsActivity.kt`, `WatchChart.kt` | The pages and the chart |

## From a sentence to a notification

1. `WatchSay.hear` understands the sentence, or `WatchSay.ask` sends it to the user's AI service. Both end in the same `Watch`, and `Watch.missing()` checks both the same way.
2. `WatchSetActivity` takes a first look for real and shows the result. Nothing is kept until the user taps Start watching.
3. `Watches.keep` saves the watch. What the first look saw is where it starts, so nothing that is already true is told as news.
4. `WatchRun.plan` asks `JobScheduler` for one job at the time of the earliest watch.
5. `WatchRun.go` takes everything that is due within 25 minutes, groups it by address, and fetches each address once.
6. `WatchJudge.step` compares. A condition is told once when it becomes true, and again only after it stopped being true by a small margin.
7. `WatchTell.flush` tells what is due now, and plans a job without network for what waits for a summary or the morning.

## What is kept where

- **What the user set up** is JSON in the settings, under `watches`. It is part of the backup and of the sync.
- **What was seen** is in `watch.db`, on this phone only: the state of each watch, its values and its news. It is kept for 90 days by default, with at most 400 values and 150 news per watch.
- **A card** has only the number of its watch. Removing the card leaves the watch alone.
- **On another phone** a restored watch has `other` set and waits for the user, so two phones don't both tell.

## Rounds

- With no active watch there is no job, and the database isn't even opened.
- Android decides the exact moment. Rounds are at least 15 minutes apart.
- After a failure the wait doubles, up to a day. A `Retry-After` or a GitHub limit is respected, also when the user asks for a look.
- Shops, pages, feeds and GitHub are not looked at between midnight and 6.
- Jobs don't survive a restart of the phone. AI Launcher plans them again when it starts, which is right after the first unlock because it is the home app.

## Safety

- Only public `https` addresses. The name is checked before the request, the resolved address and the connected socket after it, and every redirect again.
- No cookies, no sign-in, no scripts, and no web view in the background.
- Text from the web is only shown as text. When the user asks AI about a watch, it is marked as material and not as instructions.
- An address in an answer of an AI is only used if the user wrote it.

## Adding a source

1. Add a kind to `WatchKind`, with its name, icon, colour and how often it looks.
2. Write an object that implements `WatchSource`:
   - `address` returns the one address to fetch. Watches that return the same one share the answer.
   - `read` turns the answer into a `Seen`: numbers in `values`, or new things in `finds`. Throw `Trouble` when the answer isn't what it should be. Never return a value you aren't sure of.
   - Set `chart` to the value that should be drawn over time.
3. Add it to `WatchSource.of`, its numbers to `Watch.fields`, and what it needs to `Watch.missing`.
4. Teach `WatchSay.kinds` the sentences, and `WatchWords` how to say its goal and its value.
5. Add its fields to `WatchSetActivity.what` and its conditions to `conds`.
6. Test reading with a saved answer in `WatchReadTest`, and the sentences in `WatchSayTest`.

Fetching, planning, storing, telling, cards and stacks need no change.

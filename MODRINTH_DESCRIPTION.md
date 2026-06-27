# 🎤 KaraokePlugin

**Run live karaoke nights on your Minecraft server — singers, judges, crowd, and all the drama.**

KaraokePlugin gives hosts a complete toolkit for running karaoke events: assign performers, manage a live judge panel, let the audience vote, keep a singer queue, and trigger stage effects — all from a clean in-game GUI. No commands to remember mid-event.

---

## 🎬 How it works

A host opens `/karaoke` to get the control panel. They start the event — the crowd is teleported to the listener deck, judges take their bench and receive coloured name suffixes (`[J1]`, `[J2]`...), and LuckPerms roles are applied automatically. The first singer is assigned from the GUI, takes the stage, and the audience opens `/vote` to vote yes or no. Judges vote too, with higher weighting. Scores accumulate across all singers throughout the night, and at the end the host hits **Declare Winner** for a top-3 broadcast with full score breakdown.

---

## ✨ Features

**Event Management**
- Start and stop with a single button, or use `/karaoke time 5m` to run a public countdown
- Countdown auto-starts the event when it hits zero (configurable)
- When the event ends, every player is teleported to spawn automatically

**Roles via LuckPerms**
- Singer, judge, and listener roles are applied and removed automatically via console commands
- Every LP command is configurable in `config.yml` — no rebuild needed to change them
- Judge suffixes (e.g. `[J1]`) applied via LP meta, customisable including colour and format

**Scoring**
- Judges and audience vote separately — configurable point weights for each
- Live judge display blocks in the world flip from yellow → green or red as votes come in
- Leaderboard GUI tracks scores across the whole event
- Winner announcement shows top 3 with judge and audience score breakdown

**Singer Queue**
- Add multiple players to a waiting list from the GUI
- Advance through them one by one with **Next Singer**
- Optional per-singer round timer with title milestones (60s, 30s, 10s, 5s, 3, 2, 1...)
- Auto-advance queue when the round timer expires

**Stage Effects**
- **Stage Drop** — removes the floor under the singer; restores after a configurable delay. If the singer dies, they're teleported back to the stage on respawn
- **Execution Chamber** — teleports the singer to a separate room and triggers a redstone block

**Event Commands**
- Run any commands for every online player when the event starts or ends
- Each player gets temporary `*` permissions so warps and kits work for everyone

**PlaceholderAPI**
- 9 placeholders for scoreboards: `%karaoke_singer%`, `%karaoke_event_active%`, `%karaoke_my_score%`, and more

---

## 📋 Commands

| Command | Description |
|---|---|
| `/karaoke` | Open the admin control panel |
| `/karaoke start` / `stop` | Start or stop the event |
| `/karaoke time <duration>` | Start a countdown (`5m`, `2m 30s`, `90s`) |
| `/karaoke add/remove singer/judge <player>` | Manage roles manually |
| `/karaoke queue add/next/clear` | Manage the singer queue |
| `/karaoke drop` | Drop the stage floor |
| `/karaoke execute` | Trigger the execution chamber |
| `/karaoke winner` | Announce top-3 results |
| `/karaoke setup` | Capture all required locations |
| `/vote` | Open the voting GUI |

---

## ⚙️ Setup

1. Install the jar into `/plugins/`
2. Start the server to generate `config.yml`
3. Set your LuckPerms group names under `roles:` and adjust `luckperms-commands:` if needed
4. Run `/karaoke setup` in-game to capture locations (stage, judge bench, listener deck, spawn, trapdoor region, execution chamber)
5. Run `/karaoke start`

All captured locations persist in `data.yml` through restarts.

---

## 🔗 Dependencies

| | Required |
|---|---|
| [LuckPerms](https://luckperms.net/) | Soft — roles won't apply without it |
| [PlaceholderAPI](https://hangar.papermc.io/HelpChat/PlaceholderAPI) | Soft — placeholders won't work without it |

**Requires Paper 1.21.1 · Java 17**

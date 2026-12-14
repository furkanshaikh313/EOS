# Chat context

A summary of the conversations in which EOS was developed with an AI assistant. It is not a transcript: personal details, local paths and raw logs are left out because this repository is public.

## Requests, in order

| # | Asked for | Result |
| --- | --- | --- |
| 1 | Is the Android port ready? | Ready to test, not for public release |
| 2 | Why does it not look and feel like Delta? Focus on both looks and smoothness | New look and frame timing |
| 3 | Does it have multi-platform support? | Android only; seven game systems |
| 4 | Does it have all of Delta's convenience features? | Compared, then worked through the list |
| 5 | Better save states, then the N64 restart fix | Done |
| 6 | Cheat switches and fast-forward speeds | Done |
| 7 | Skins for every console; call it EOS, not Delta | Done |
| 8 | An icon, then a better one | Second design kept |
| 9 | A button to collapse the "second screen", upright and sideways | Collapsible controls |
| 10 | A DS game would not open; can the app send logs? | Fixed, and Share logs added |
| 11 | "I meant the second DS screen" | One-screen mode |
| 12 | Put it on GitHub; why is the folder 15 GB? | Repository created; the size is build tools |
| 13 | A description and release text that avoid console brands | Brand-free text that is accurate about what the app is |
| 14 | No music in games | Sound fixes; waiting for confirmation |
| 15 | Where is the classic NES layout? Make it follow the new layout, buttons included | Retro skin |
| 16 | Put all project knowledge on its own branch, without AI contributor lines | This branch |

## Preferences

- Looks and smoothness are equally important.
- The name is EOS.
- Layouts must work both upright and sideways, with buttons rearranged to suit.
- Replies should be short and practical, with the APK's location.
- Commits should not carry an AI co-author line.
- Check for new commits before pushing.

## Decisions and why

| Decision | Reason |
| --- | --- |
| Keep the old application ID | Changing it would lose everyone's games and saves |
| Keep crediting Delta | EOS is built from its project and license |
| Describe the app as what it is | People installing it should not be misled |
| Draw skins in code | They adapt to every layout, and no artwork is borrowed |
| Make Retro the NES default | That look was asked for, and an import step is easy to miss |
| Run games in a separate process | A core crash must not take down the library |
| Summarise chats here | The repository is public |

## Open

- Does the sound fix work on the phone?
- Offered and not yet chosen: cloud sync, RetroAchievements, faster N64 graphics, a release signing key.

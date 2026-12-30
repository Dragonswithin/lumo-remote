# Player library for paired phones · Version 1

## Access and discovery

Use /lumo/player/library over pinned Wi-Fi or Bluetooth. Check AUTH and controller rights on every call.
Unpaired and assistant tokens get HTTP 403 REQUIRES_PAIRING. URI_NOT_FOUND or unknown VERSION hides Library.
Existing /lumo/player controls stay separate.

GET returns ITEM {VERSION:1, STATE:CLOSED|ALLOW_ON_TV|READY}. When Player is open add VISIT and NEXT. Another
input or closed Player gives CLOSED. Show “Open Player on [TV name]”. Never launch automatically. Before
READY return no library data. Show “Allow it on the TV” for ALLOW_ON_TV.

First Library tap sends ASK once. Player asks “Let [phone name] browse your library?” Use literal text, at
most 32 characters without controls. Allow lasts for this pairing until revoked in Player settings or
unpaired. Not Now or 30 s of silence leaves access off. Ask again only on another tap. During video show just
an edge notice and allow in settings. After two Not Now replies for this pairing, ASK silently returns
ALLOW_ON_TV until allowed there.

## Requests and replies

PUT UTF-8 JSON {VERSION:1,VISIT,SEQ,OP} plus fields below, ≤4,096 bytes. HTTP 200 STATUS.RESULT=SUCCESS
carries ITEM {VERSION:1,SEQ,STATE} plus result fields. OP and STATE are strings. VISIT, LIST and REF are
opaque strings of 32 lowercase hex digits except ROOT.

- **ASK**  No extra fields. Return READY or ALLOW_ON_TV. Other calls before consent get ALLOW_ON_TV.
- **LIST**  REF, OFFSET, LIMIT. REF="ROOT" lists sources. Sources give shelves. Shelves and folders give
  children. STATE=PAGE adds LIST, ROWS (array) and NEXT_OFFSET (integer or null).
- **SEARCH**  Source REF, QUERY (1–128 Unicode scalars, nonblank), OFFSET, LIMIT. Same PAGE. USB supports
  independent folder browsing only.
- **TITLE**  Item REF. STATE=TITLE adds ROW and ABOUT (plain text, ≤512 Unicode scalars).
- **ART**  Item REF. STATE=ART adds JPEG (padded base64, ≤160 × 160 px, ≤24 KiB decoded). Wi-Fi only,
  including polls. Bluetooth returns UNAVAILABLE. Wait for 300 ms of continuous row visibility. One at a
  time, behind keys.
- **PLAY**  LIST, REF, MODE="START"|"RESUME". Require a tap. Recheck membership and locks. Preserve the queue
  for Next. STATE=STARTED adds ID from /lumo/player, null for photos.

## Pages and privacy

Reuse player_home, player_list, player_search and player_title library reads. OFFSET 0–5000. LIMIT 1–20 on
Wi-Fi or 1–8 on Bluetooth. Cap complete JSON replies at 16 KiB or 4 KiB respectively. Page early. ART alone
allows 34 KiB.

ROW = {REF,KIND,NAME,SUBTITLE,DURATION_MS,RESUME_MS,FLAGS}. KIND is source, shelf, folder, show, season,
film, episode, artist, album, song, book, chapter, photo or video. Times are unsigned integers or null. FLAGS
lists supported strings from LIST, SEARCH, TITLE, ART, PLAY, RESUME.

Filter locks before search, counts and paging. Recheck every result, including art. Hidden and absent items
both give STATE=UNAVAILABLE. NAME and SUBTITLE are strings ≤96 Unicode scalars each. Strip controls and
display literally. No markup or logging. Keep sign-ins, server URLs and paths on the TV. Phone cache in RAM
only.

Keep at most two phones with visits. A third gets BUSY. Keep eight lists per visit, oldest evicted first.
References from that list alone give STATE=STALE. Reread that list at the same offset.

## Waiting and interruption

VISIT binds to phone and Player session. Accept uint32 SEQ=NEXT from 1, increment and rotate VISIT before
wrap. Keep one operation and its result for 30 s or until replaced. Exact duplicates return the same reply
without execution. Conflicting reuse gives INVALID_PARAMETER.

A new LIST, SEARCH, TITLE or PLAY cancels a running LIST, SEARCH, TITLE or ART. A running PLAY cannot be
replaced and gives BUSY. Slow work returns STATE=PENDING within 250 ms. Poll GET
/lumo/player/library?VISIT=v&SEQ=n after 500 ms, then every second for up to 30 s. Free the link between
polls. After a lost PUT poll only. Never retry PLAY. Check playback if uncertain.

Recheck GET every 5 s while visible, except while polling an operation. Replies also report CLOSED or
ALLOW_ON_TV without data on close or revocation. Either event, sign-out, lock changes or source removal
cancels work and expires VISIT and references. Clear on change, disconnect or background. For expired visits
return STATE=STALE and refresh GET. Other errors use STATUS.RESULT=INVALID_PARAMETER, BUSY or FAILURE.

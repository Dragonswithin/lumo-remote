# Player library for paired phones · Version 1

## Access and discovery

Use /lumo/player/library over pinned Wi-Fi or Bluetooth. Check AUTH and controller rights on every call.
Unpaired and assistant tokens get HTTP 403 REQUIRES_PAIRING. URI_NOT_FOUND or unknown VERSION hides Library.
Existing /lumo/player controls stay separate.

GET returns ITEM {VERSION:1, STATE:CLOSED|ALLOW_ON_TV|READY}. When Player is open add VISIT and NEXT. Another
input or closed Player gives CLOSED. Show “Open Player on [TV name]”. Only the Open Player button launches
it. Continue the 5 s checks. Before READY return no library data. Show “Allow it on the TV” for ALLOW_ON_TV.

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
- **LIST**  REF, OFFSET, LIMIT. REF="ROOT" lists sources, then shelves and children. STATE=PAGE adds LIST,
  ROWS and NEXT_OFFSET (integer or null). Pages of a parent or search share one LIST in this visit.
- **SEARCH**  Source REF, QUERY (1–128 Unicode scalars, nonblank), OFFSET, LIMIT. Same PAGE. USB supports
  independent folder browsing only.
- **TITLE**  Item REF. STATE=TITLE adds ROW and ABOUT (plain text, ≤512 Unicode scalars).
- **ART**  Item REF. STATE=ART adds JPEG (padded base64, ≤160 × 160 px, ≤24 KiB decoded). Wi-Fi only,
  including polls. Bluetooth returns UNAVAILABLE. Wait for 300 ms of continuous row visibility. One at a
  time, behind keys.
- **PLAY**  LIST, REF, MODE="START"|"RESUME". Require a tap. The TV checks membership and locks before
  ending anything. On success it saves the current position, replaces playback and preserves the selected
  queue for Next. STATE=STARTED adds ID from /lumo/player, null for photos.

On Play or Resume the phone reads /lumo/player. For a playing or paused film or video ask once,
‘Stop “[title]” and play this?’ If playback is unknown ask ‘Something is playing. Stop it and play this?’
Cancel and dismissal send no command. Play sends the original choice once, even if the previous film
ended during the question. Never send a separate Stop. Music, audio chapters, photos and idle need no prompt.

## Pages and privacy

Reuse player_home, player_list, player_search and player_title. OFFSET 0–5000. Phone requests LIMIT 20 on
Wi-Fi or 8 on Bluetooth. Cap JSON at 16 KiB or 4 KiB respectively. Page early. ART alone allows 34 KiB. On
loss of Wi-Fi during LIST or SEARCH, drop it and request 8 with a fresh SEQ.

LIST and SEARCH pages with the same LIST come from one snapshot. The TV keeps it for up to 60 seconds
after the last page read. OFFSET 0 always loads fresh. Pull to refresh restarts the current folder or
submitted search at OFFSET 0 with a new SEQ. Return to the top and replace the old rows and artwork.

After more than 60 seconds without a page the TV may reload the list. The same LIST can grow, shrink or
change order. Drop duplicate REF values, including across pages. Follow NEXT_OFFSET even when every row
was a duplicate. A null NEXT_OFFSET ends the list. Never infer the total or next offset from a prior page.
TITLE, ART and PLAY always check the live item. A previously listed REF can now return UNAVAILABLE.

ROW = {REF,KIND,NAME,SUBTITLE,DURATION_MS,RESUME_MS,FLAGS}. KIND is source, shelf, folder, show, season,
film, episode, artist, album, song, book, chapter, photo or video. Times are unsigned integers or null. FLAGS
lists supported strings from LIST, SEARCH, TITLE, ART, PLAY, RESUME.

Filter locks before search, counts and paging. Recheck every result, including art. Hidden and absent items
both give STATE=UNAVAILABLE. NAME and SUBTITLE are strings ≤96 Unicode scalars each. Strip controls and
display literally. No markup or logging. Keep sign-ins, server URLs and paths on the TV. Phone cache in RAM
only.

Two phones with visits at most. A third gets BUSY. Eight LISTs per visit, oldest evicted first. Each retains
its 200 most recently read references until eviction. Expired references give STATE=STALE only for that list.
Reread at the same offset. For an expired parent, try the nearest surviving ancestor once, then show a
message.

## Waiting and interruption

VISIT binds to phone and Player session. Accept uint32 SEQ=NEXT from 1, increment and rotate VISIT before
wrap. Keep one operation and its result for 30 s or until replaced. Exact duplicates return the same reply
without execution. Conflicting reuse gives INVALID_PARAMETER.

A new LIST, SEARCH, TITLE or PLAY cancels a running LIST, SEARCH, TITLE or ART. A running PLAY cannot be
replaced. Slow work returns STATE=PENDING within 250 ms. If the TV reserves a PLAY sequence but its
programs lose contact, return STATE=PENDING. An accepted PLAY finishes on the TV within 10 seconds
even if the phone disconnects. Polls only read the result.

Poll GET /lumo/player/library?VISIT=v&SEQ=n for up to 30 s. For PLAY wait 250 ms before each of the first
two polls. For other operations wait 500 ms before the first poll. After that poll every second.
Free the link between polls. After a lost PUT poll only. Never retry PLAY.

During a short outage leave the current title open with Play disabled. Keep the original PLAY
deadline, VISIT and SEQ while the phone app is in the foreground on the same TV. On reconnect
read that result first, even if the user left the library. STARTED needs no message. Show a
refusal once on the title or as a short message on the current page. Never reopen a page.

On STALE, CLOSED or expiry, read /lumo/player once when reachable. Stay quiet if the selected
kind and title match the playing or paused item. Otherwise show “Check the TV to see whether
playback started.” A first STALE after a BUSY error has the special meaning below.

For PLAY, STATUS.RESULT=SUCCESS with ITEM.STATE=BUSY is final for that SEQ. Loading, seeking or
changing tracks prevented the switch. Nothing changed. Keep the title and list and show
“The TV is busy. Try again in a moment.”

STATUS.RESULT=BUSY means the request was not accepted. Earlier TVs could also return this error
after accepting PLAY. Keep the title open and poll the same VISIT and SEQ once. A matching STALE
on that first read confirms nothing started. Show the same busy message. PENDING resumes normal
polling. Handle STARTED or any other final state as usual. A second BUSY error leaves the outcome
uncertain. Never repeat PLAY. For other operations keep the usual error handling.

For PLAY, UNAVAILABLE can also mean a TV key interrupted the switch or opening failed after the
previous item stopped. Show “Playback didn't start. Try again or refresh the library.” Only another
tap may start a new PLAY. Other operations retain their existing unavailable message.

Recheck GET every 5 s while visible, except while polling an operation. Replies also report CLOSED or
ALLOW_ON_TV without data on close or revocation. Either event, sign-out, lock changes or source removal
cancels work and expires VISIT and references. Clear on change, disconnect or background, except for
the pending PLAY above. Revocation always clears the library immediately. For expired visits return
STATE=STALE and refresh GET. Other errors use STATUS.RESULT=INVALID_PARAMETER, BUSY or FAILURE.

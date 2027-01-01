# Planning without a download

With **Live map and routes** on (off on new installs; existing installs keep their choice), Longcut plans beyond your downloaded regions: it fetches small road sections from [BRouter](https://brouter.de) and computes the routes on the phone, also round trips, rerouting and Android Auto. OpenFreeMap then sees which map area you view and BRouter which road sections you load. Online address search has its own switch. Downloaded regions always come first ([why](../README.md#regions)).

**Long trips** (a car from Dénia to Hamburg) are planned too. The app reads from BRouter's file directories how much road data each square holds, finds a rough way over land, loads only a band along it and, far from your stops, only the bigger roads. Where that band breaks, it loads more around the spot and tries again. No routing service is asked. A progress bar shows how far the loading is.

After a wrong turn on such a trip the app does not plan all of it again: it leads you back to the planned way about 50 km further on, by whatever is quickest. More than 20 km off it, or with less than about 60 km left, it plans anew.

**Opening hours** count here too. On foot, by bike or e-scooter, gates, parks and cemeteries with hours in OpenStreetMap close the way like in a downloaded region (on long trips only near your stops). The route page says when your destination is shut on arrival or shuts within half an hour of it, and guidance warns you when a jam or a break gets you there too late. Outside your regions the hours come from [Overpass](https://overpass-api.de). The destination needs the same name as the place you picked.

Where OpenStreetMap has no hours, for a place you open or plan a route to, Longcut reads them from the place's own website (only if the page states them as schema.org data) and, if you stored a TomTom key, from TomTom. The place page names that source. Without any of these the app says nothing. It never guesses.

**TomTom key, without ever paying:**

1. Open [my.tomtom.com](https://my.tomtom.com/) and create an account.
2. Do not add a payment method and do not top up. Then it cannot cost money: above the free monthly limit TomTom answers `429` (refused) instead of billing ([FAQ](https://docs.tomtom.com/platform/documentation/status-and-support/faqs), read 2026-12-30).
3. Open [API & SDK Keys](https://my.tomtom.com/keys) and copy "My first API key".
4. In Longcut open Settings, **AI and keys**, TomTom: tap paste, then check and save.
5. Turn on **Live map and routes** (Settings, Internet). Live traffic (Settings, Driving) uses the same key.

Free per month on 2026-12-30 ([pricing](https://docs.tomtom.com/pricing)): 2,500 searches of the Search API, which the hours use. Longcut asks at most twice an hour per destination. Without a key everything else works as before.

| Measured on 2026-12-29, on an ARM server with a fast line | Route | Time | Road data | Peak memory |
|---|--:|--:|--:|--:|
| Dénia → Hamburg, car | 2,411 km | about 20 s | about 66 MB | about 500 MB |
| Dénia → Valencia, car or on foot | 111 / 112 km | 2–3 s | about 3–5 MB | about 180 MB |
| Hamburg → Berlin, car | 299 km | 7 s | about 14 MB | about 500 MB |

**Not measured on a phone.** On mobile data and a phone processor expect minutes for the longest trips, so use Wi-Fi; a phone with little memory may close the app or give up. A trip that needs a ferry can fail, and so can one to an island far out at sea. For routes built this way, scenery is estimated from road data and spoken directions have no street names. Downloaded regions are richer.

/**
 * Maps downloaded catalog IDs to display categories in memory. Pure lookups do no I/O and have no
 * failure side effects.
 */
package app.lumoremote

// Editorial categories for IDs supplied by the downloaded catalog.
internal val categoryIds =
    linkedMapOf(
        R.string.category_streaming_services to
            "128 130 151 19 2142 2143 2203 2218 2262 2566 33 34 40 44 6 76 86 88 9 91 97"
                .split(" "),
        R.string.category_live_tv to
            "12 138 150 2178 2250 2347 2471 2568 2574 2593 2601 2661 27 45 48".split(" "),
        R.string.category_tv_networks to
            "108 129 160 161 162 2222 2223 2224 2225 2226 2240 2247 2263 2388 2420 2603 43"
                .split(" "),
        R.string.category_free_movies_and_tv to
            ("104 2140 2145 2196 2197 2198 2199 2200 2202 2233 2272 2276 2277 2278 2279 " +
                    "2281 2298 2299 2300 2301 2302 2303 2304 2305 2307 2330 2331 2383 2443 2459 " +
                    "2464 2473 2554 2573 2600 47 49 90")
                .split(" "),
        R.string.category_movies to
            "176 2154 2155 2274 23018 2470 2492 2551 2571 78 82 93 94".split(" "),
        R.string.category_kids_and_family to
            ("103 106 112 115 123 124 148 152 171 2267 2269 2315 2316 2317 2346 2359 2366 " +
                    "2398 2425 2430 2438 2442 2456 2482 2543 2558 2559 2562 2590 2605 2622 290 46 " +
                    "73 92")
                .split(" "),
        R.string.category_sports to
            "109 135 2249 2292 2297 2377 2401 2406 2412 2414 2415 2469 2549 2556 2565 2588 2609 2629 2671 57 83"
                .split(" "),
        R.string.category_news_and_weather to
            ("111 149 181 2190 2204 2213 2214 2215 2216 2217 2253 2266 2288 2293 2294 2295 " +
                    "2310 2334 2335 2336 2337 2338 2339 2340 2344 2365 2368 2396 2403 2426 2435 " +
                    "2476 2517 2545 2585 2586 2604 2676 35 56 85")
                .split(" "),
        R.string.category_documentaries_and_learning to
            "120 2137 2206 2306 2557 2623 2650 2651 37 74".split(" "),
        R.string.category_outdoors_and_hobbies to
            "192 207 2124 2211 2232 2239 2264 2271 2286 2296 2353 2370 2387 2436 2544 2546 2561 2598"
                .split(" "),
        R.string.category_comedy_and_reality to
            "164 172 179 2116 2265 2268 2367 2405 2455 2463 2484 2493 2547 2550 2560 2563 2597"
                .split(" "),
        R.string.category_espanol to
            "113 118 165 2120 2287 2360 2421 2472 2578 2579 2580 2581 2652".split(" "),
        R.string.category_international_and_anime to
            "144 157 2261 2273 2275 2280 2291 2342 2354 2409 2434 2451 2481 2552".split(" "),
        R.string.category_faith to "2285 2341 2380 2474 2479 2491 2553 2572 2594".split(" "),
        R.string.category_lgbtq to "188 2483 2485 2564".split(" "),
        R.string.category_music_and_radio to
            "11 156 2212 2308 2325 2327 2379 2382 2458 2596 2648 2658 70 77".split(" "),
        R.string.category_games to "101 256 2643 2644 2645 2646 2647".split(" "),
        R.string.category_gaming_videos to
            ("132 208 209 2237 2311 2312 2313 2314 2318 2319 2323 2376 2386 2391 2392 2399 " +
                    "2400 2427 2441 2445 2466 2467 2468 2591 2595 2599 2642")
                .split(" "),
        R.string.category_art_and_relaxation to "2345 2361 2488 2555 2569 2570 71".split(" "),
        R.string.category_shopping to "2236 2343".split(" "),
    )
internal val categoryById =
    categoryIds.entries.flatMap { (name, ids) -> ids.map { it to name } }.toMap()

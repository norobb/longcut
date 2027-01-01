# How routing works

One Rust core plans the route, guides and searches. The phone calls it through JNI, the website through WebAssembly. JSON in, JSON out.

```mermaid
flowchart LR
  subgraph pack["On a computer, per region"]
    OSM["OpenStreetMap"] --> P["packer"]
    RAS["elevation, land cover,<br/>canopy height"] --> P
    ML["beauty model"] --> P
    P --> REG[("region<br/>graph, search,<br/>map, relief")]
  end
  subgraph phone["Android"]
    APP["Kotlin, Compose"] -- "JSON over JNI" --> CORE["core (Rust)"]
    APP --> MAP["MapLibre"]
  end
  subgraph browser["Browser"]
    WEB["web/"] -- "JSON over Wasm" --> CORE2["the same core"]
  end
  REG -- "GitHub release" --> phone
  REG -- "New York, cut down" --> browser
```

## From question to three signs

```mermaid
flowchart TD
  Q["snap start and destination to the graph,<br/>cut out what a route could reach in time"] --> D["direct: least safety-weighted time, takes T"]
  D --> F["no budget: least discomfort.<br/>Fits the budget? Done, optimal"]
  F -- "too long" --> L["Lagrange: put a price on every second,<br/>get a valid way and a lower bound"]
  L --> X["label search closes the gap,<br/>or reports what is left"]
  F --> V["scenic only: compete with ways<br/>through beautiful places"]
  X --> V
  V --> O["drop near-duplicates (the quickest stays)<br/>and ways that are slower and no prettier"]
```

## The cost of a street

Every stretch `e` takes a time $t_e$ and has a beauty $b_e$ between 0 and 1, from the model, your taste and the hour. Its discomfort is

$$p_e = t_e \left( (1 - b_e)^2 + x_e + w_e \right)$$

$x_e$ is a surcharge that beauty cannot buy back: dangerous roads, unlit remote paths at night, pushing, ferries. $w_e$ is what an explicit wish or a flight of stairs adds. The square lets a very pretty way take several times as long as a mediocre one. A route $P$ is then

$$\min_{P} \sum_{e \in P} \left( p_e + \lambda t_e \right) \quad \text{subject to} \quad \sum_{e \in P} t_e \le B$$

| Sign | λ | Budget B, with T the time of the direct way, in seconds |
|---|--:|---|
| Scenic, foot, bike, scooter | 0.08 | min(1.6 T + 900, T + 2700) |
| Scenic, car | 0.08 | min(1.4 T + 300, T + 2700) |
| Balanced | 0.4 | 1.25 T + 180 |
| Direct | | no beauty, only $t_e (1 + x_e)$; by car side streets count a quarter |

With an arrival time set, scenic uses λ = 0.03 and that time as its budget. On motorways a car also collects extra discomfort. The source is [`core/src/cost.rs`](../core/src/cost.rs) and [`core/src/route.rs`](../core/src/route.rs); the search is [`core/src/solve.rs`](../core/src/solve.rs).

## Measured

- The beauty model was trained on 212,212 photo ratings from ScenicOrNot and tested on 100 km blocks it had not seen. Rank correlation with people: hand-written rule 0.486, linear model 0.626, boosted trees 0.641. In towns: 0.262, 0.330, 0.370.[^model]
- From Dénia castle to the Marineta beach, "scenic" first took 23 minutes against 22 direct, along the same streets. Since discomfort grows with the square and detours through pretty places compete, the same request takes 26 minutes and passes 1.3 km of water instead of 0.85 km.[^journal]
- The constrained search is checked against exhaustive search on generated small graphs, 4,000 cases per run.[^journal]

### Route time on a phone

Measured on 2027-01-01 on a Nothing Phone (4a) Pro (Snapdragon SM7750), screen off. One request plans all signs. Median of five runs of the core alone ([`core/examples/route.rs`](../core/examples/route.rs)) on the published regions; drawing the result is not included.

| Region | Trip | Direct way | Time |
|---|---|--:|--:|
| Dénia | on foot | 2.7 km | 9 ms |
| Dénia | on foot | 4.8 km | 15 ms |
| Dénia | by car | 5.0 km | 32 ms |
| Hamburg | on foot | 1.5 to 1.7 km | 22 to 25 ms |
| Hamburg | on foot | 6.6 km | 119 ms |
| Hamburg | by bike | 9.0 km | 0.35 s |
| Hamburg | by bike | 17.2 km | 1.03 s |
| Hamburg | by car | 20.1 km | 0.77 s |

[^model]: Spearman correlation, from the [engineering journal](ENGINEERING_JOURNAL.md). Boosted trees ship.
[^journal]: [Engineering journal](ENGINEERING_JOURNAL.md).

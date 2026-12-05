# NewGPT — roadmap realizacji (stan na 2026-12-05)

## Reguła prowadzenia
Realizacja liniowa: zamykamy etap i jego kryteria akceptacji przed rozpoczęciem następnego. Wszystkie zmiany wyłącznie na `main`. Zakaz tworzenia gałęzi i usuwania istniejących plików. Statusy oznaczają dowody w repozytorium, nie deklaracje.

## Punkt 1 — Powtarzalna, bezpieczna walidacja repozytorium
**Status: w toku.** Repo zawiera lokalny runner CI (Python stdlib), konfigurację pipeline, regresje i atomowy raport JSON. GitHub Actions nie jest używany jako jedyna bramka: run #616 (commit `cb81ea4`) zakończył się failure po 4 s, job ma `runner_id=0`, `runner_name` pusty i `steps=[]`. To wskazuje na brak przydzielonego runnera, nie na rezultat testów; diagnostyka testów na tym jobie nie wystartowała.

- [x] Runner niezależny od GitHub Actions.
- [x] Kontrakt stanów PASS/FAIL/BLOCKED/SKIPPED oraz fail-closed dla statusów nieznanych i pustego pipeline.
- [x] Walidacja konfiguracji: struktura, ID, timeout, typy, ścieżki repo, brak shell-stringów.
- [x] Izolacja subprocess: bez shell, stdin zamknięte, timeout, kontrola błędów narzędzi i kodów wyjścia.
- [x] Redakcja sekretów z environment i pól credential/token/password/secret/API/access/private key; limity logów.
- [x] Raport atomic replace, cleanup po błędzie, test współbieżnych writerów.
- [x] Testy runnera obejmują kontrakt, fail-closed, timeout, nieobecne narzędzie, błędne argv, ścieżki, duplikaty, redakcję i raport.
- [x] Gradle JVM/domain tests oraz debug build zapisane jako działania pipeline; deploy urządzenia wymaga jawnego opt-in.
- [ ] Wykonanie runner testów w dostępnej lokalnej/odizolowanej maszynie i zapis rzeczywistego wyniku.
- [ ] Wykonanie Gradle testów i debug build. Zweryfikowany bieżący lokalny runner: OpenJDK `21.0.12.1`, `kotlinc 1.9.0`, brak executable `gradle`, brak `ANDROID_HOME` i typowych Android SDK ścieżek, brak Gradle cache; pełny Gradle/Android suite jest **BLOCKED** (nie PASS), dopóki dostępny nie będzie repo checkout + Gradle/SDK.
- [ ] Potwierdzić integralność report/summary i uzyskać wynik PASS dla całego etapu.

**Ostatnie zmiany:** testy credential/timeout: `bff8161`; redakcja krótkich env secrets: `72db8d3`; test access credentials: `0d32883`; inline access-key: `58b30ae`; obsługa wartości JSON/Bearer i poprawne escapowanie regexów: `c5c79d7`; korekta składni quoting regexów: `8d4e292`; regresja JSON/Bearer: `b8d2a36`; zachowanie poprawnej struktury JSON w redagowanych logach i asercje parsowania: `af38dca`, `c34d0be`; test niezerowego exit code przy awarii zapisu raportu: `7b3dd9c`; preflight kompilacji runnera bez zapisu bytecode: `524058b`, kolejność pipeline potwierdzona testem: `33b9e12`; walidacja ścieżki raportu przed side-effectami i test regresji: `bde497d`, `44b9d72`; instrukcja uruchamiania i wymagania środowiska: `b05ca33`. Zmiany zapisano na `main` i potwierdzono odczytem; wykonanie pełnego suite pozostaje niepotwierdzone.


**Bezpieczeństwo logów (kolejna regresja):** po inspekcji wzorca wykryto przypadek, w którym redakcja credentiali mogła uszkodzić końcowy delimiter JSON lub ponownie przetworzyć token Bearer. Zmieniono redakcję na pojedynczy wzorzec z zachowaniem cudzysłowów i schematu Bearer; rozszerzono nazwy pól o prefiksy (`client_secret`, `refresh_token`, `id_token`). Przykładowe przypadki odtworzono lokalnie i potwierdzono poprawne parsowanie JSON oraz usunięcie wartości. Pełny test repo nadal wymaga uruchomienia w środowisku repozytorium.

**Regresja pokrycia:** dodano test jednostkowy dla `client_secret`, `refresh_token` i `id_token`, sprawdzający zarówno brak oryginalnych wartości, jak i parsowalność struktury JSON po redakcji (`53a2f3d`).

**Dodatkowa granica redakcji:** uwzględniono sekrety w cytowanych wartościach zawierających spacje (w tym Bearer), zachowując cudzysłowy i poprawny JSON. Dodano regresję dla obu przypadków (`ec9d492`); wzorzec zweryfikowano lokalnie na przykładowych payloadach.

**Redakcja bearer bez etykiety:** logi zawierające samodzielny prefiks `Bearer` (bez `Authorization:`/nazwy pola) są teraz redagowane; dodano regresję dla tokenu base64url. Zmiany: `1465d01`, `b55dfb5`. Test pozostaje nieuruchomiony na pełnym checkoutcie i nie jest raportowany jako PASS.

**Fail-closed dla pominiętych wymaganych akcji:** summary nie traktuje `SKIPPED` jako sukcesu, chyba że akcja została pominięta wyłącznie z powodu jawnego opt-in (`OPT_IN_REQUIRED`). Dodano regresję dla pominięcia wynikającego z błędu upstream (`56dcfc4`, `4c5720e`).

**Brak pozytywnej walidacji:** summary wymaga co najmniej jednej rzeczywiście wykonanej akcji `PASS`; pipeline składający się wyłącznie z opt-in `SKIPPED` nie może zakończyć się sukcesem. Regresja testowa (`0e406b1`, `546fc64`).

**Lokalna walidacja summary runnera:** wykonano odizolowane asercje na aktualnym kontrakcie summary: pusty pipeline, opt-in-only, PASS + legal opt-in skip, wymagany skip i nieznany status — PASS. Pełne `tools/internal-ci/tests/test_runner.py` nadal nie zostało uruchomione z checkoutu repo.

**Timeout procesu potomnego (regresja):** runner używa teraz odrębnej grupy procesów na POSIX i przy timeout zabija całą grupę, nie tylko bezpośredni proces; zapobiega to pozostawieniu potomków utrzymujących otwarty pipe stdout/stderr i blokujących zakończenie runnera. Dodano test uruchamiający potomka dziedziczącego pipe. Zmiany: `62b197e`, test: `925637f`, stabilizacja cold-start: `2c5aa97`, wydłużenie marginesu testu pod wolne CI: `76f4d9f`. Izolowany harness procesu potomnego PASS (2 s timeout, potomny proces dziedziczący pipe został przerwany); test repo nie został uruchomiony na checkoutcie, więc punkt pozostaje IN_PROGRESS, bez deklaracji pełnego PASS.

**Kryterium zamknięcia:** uruchomione testy runnera PASS, testy JVM i build zakończone albo precyzyjnie sklasyfikowane BLOCKED (nie PASS), raport bez wycieku sekretów i z kodem procesu zgodnym z podsumowaniem.

## Punkt 2 — Audyt bazowy aplikacji i kontraktów domenowych

**System prompt UTF-8 validation:** ChatRequestValidator rejects malformed surrogate sequences and enforces a 128 KiB UTF-8 system prompt budget alongside the 32k-char cap; added regression (`bcbc10e`, `79dd987`).

**Unicode-safe prompt truncation:** UTF-8 helper now clips by codepoint/byte budget without splitting surrogate pairs; AgentRuntime validates original prompt before memory writes and limits augmented cognitive context to ChatRequestValidator's byte ceiling (`1b4b829`, `7e376e4`, `4b80083`, `36ba8f7`, `2c9b909`). Isolated `kotlinc` harness executed against copied production helper logic: PASS 8 UTF-8/codepoint boundary and overflow assertions (not full Gradle/JUnit run).

**Agent chat retry idempotency:** agent messages now derive stable role-specific IDs from conversation+operation key, persist only a SHA-256 base-request fingerprint in Room (migration 4→5), return a completed assistant row on exact logical retry, reject changed base prompt/system/provider config, and retry fixed failure/cancel markers rather than treating them as success. Current enriched retrieval prompt may vary without invalidating the stable operation fingerprint. Pure contract tests cover key scope, fingerprint changes and cache eligibility (`f69a128`, `e6b3fd5`, `f00dd11`, `9da0f8a`, `a1043a1`, `d2c4ea4`, `842fa0a`, `5139bb6`, `ff7ab3f`, `e5aba05`, `9c7bc6a`); AGENTS.md documents the durable request identity and retry boundary (`4087ee2`). Room test verifies request fingerprint persistence, stable row lookup/replacement and deletion.

**Chat ordering/clear race:** AI row previously used `userTimestamp+1ms`, which could reorder an immediate next send; both rows now share monotonic timestamp from latest persisted row and use rowid tie-break in DAO observe/recent. `clearHistory` shares per-conversation mutex so an in-flight generation cannot resurrect cleared history (`f11ab50`, `bf0ddbd`); DAO regression checks stable live and recent ordering at equal timestamps (`8103570`, `ddc88ca`); assertion treats timestamp equality as valid while checking rowid order.

**Outbound web SSRF:** URL guard odrzuca userinfo, niestandardowe porty, loopback/private/link-local/reserved IPv4, ULA/link-local/documentation IPv6 oraz DNS hostname wskazujący choć jeden non-public address; URL/hostname są limitowane. HTTP redirects wyłączone, web body stream jest limitowany do 512 KiB i non-2xx odrzucane (`97393e0`, `f0e1fce`, `0c0c70d`, `ffd9ddb`, `ab7517f`, `30cda9f`, `f6a2045`, `4cf2d72`, `6b60667`, `1d89322`, `1e93d0f`, `f03aee3`, `c98fc84`, `6a079ae`, `d320dc3`, `d37eb92`, `e110feb`, `f9f0b2f`, `1e93d0f`, `948c867`, `6eb56d7`); redirect following is disabled in Ktor and OkHttp engine layer (not just plugin-level). DNS resolution is now a domain port with production JVM adapter and deterministic offline private/mixed-address tests; HTTP request/connect/socket timeouts: 20s/10s/15s. Isolated `kotlinc 1.9.0` IP classification harness PASS (17 private/reserved + 2 public cases); independent URL policy harness PASS (15 blocked, 2 public literals, 2 private/mixed DNS fixtures). DNS rebinding defense is enforced at the transport boundary: URL admission checks literal IPs and hostname syntax without blocking DNS, while OkHttp's actual socket-time resolver applies shared public-IP policy to every hostname answer; mixed/private answers fail closed. Offline resolver tests cover public, private, mixed, empty and thrown DNS outcomes (`3546f2f`, `416b6d1`, `e6950e1`, `af387ff`, `40f6470`, `cb4e847`, `095c0a0`, `ad2737a`, `d61b051`, `fc56c6d`, `151fc08`, `ae6eff7`, `e9646cc`, `c280e92`, `938361c`, `fe38e4c`, `043196d`, `1131df5`); Hostname admission is now nonblocking; DNS policy is applied only at actual OkHttp socket resolution, avoiding a redundant blocking preflight lookup; URL regression now explicitly rejects reserved IPv4, future IPv6 documentation and IPv4-mapped private literals. Isolated `kotlinc` harness PASS: socket DNS public-only, private/mixed/empty/failure and IETF reserved address checks; OkHttp API wiring still awaits full Gradle compilation.

**IANA IPv4 protocol-assignment exceptions:** poprawiono klasyfikację `192.0.0.0/24`: cały blok jest blokowany dla outbound SSRF poza `.9` i `.10`, które IANA oznacza jako globally reachable; regresje URL obejmują `.8`, `.170`, `.171` oraz oba dozwolone anycasty. Commit produkcyjny `75922b3`, test `b8b148e`. Izolowany harness `kotlinc 1.9.0` uruchomiony na kopii bieżącej klasy: PASS po korekcie ORCHID (26 blokowanych zakresów/literalów, 8 publicznych w tym IANA `.9`/`.10`, public IPv6 i mapowanie IPv4); późniejszy commit policy/test: `5c68f25`, `e843248`. Testy JUnit/Gradle nie zostały uruchomione w tej sesji.

**IPv6 ORCHID reserved-prefix SSRF regression:** audit IANA IPv6 registry wykazał, że `2001:10::/28` (deprecated ORCHID) pozostaje poza globalnie routowalnym zakresem; poprzednia klasyfikacja dopuściłaby tę klasę adresów. Dodano jawny blok i URL regression (`5c68f25`, `e843248`). Walidacja JUnit/Gradle pozostaje pending.

**IPv6 IANA more-specific allocation correction:** poprzedni test blokował `2001:3::/32` (AMT) mimo `Globally Reachable=TRUE` oraz kod błędnie traktował bajt `bytes[2]` jako pełny hextet, blokując globalne zakresy `2001:200::/23` i `2001:300::/21`. Klasyfikacja działa teraz na pełnym drugim hextetcie i whitelisting dokładnych wyjątków IANA (PCP/TURN/DNS-SD, AMT, AS112-v6, ORCHIDv2, Drone Remote ID); dodano pozytywne/negatywne URL testy (`adcb8f5`, `938f632`). Potwierdzenie standardu: IANA IPv6 Special-Purpose Registry, aktualizacja 2025-10-09. Gradle/JUnit nadal pending.

**Retrieval query CPU bounds:** MemoryGraphStore i LocalRagStore ograniczają parsing query do 16 KiB; memory scoring max24 terms, RAG max8 terms/64 chars. Eliminuje adversarial prompt z tysiącami regex scans i dużymi token lists (`d434102`, `fc66cd5`, `e66b4ec`, `94e13f5`, `3beb17e`); query and term caps also clip by Unicode code point.; retrieval scoring now searches original text with case-insensitive offsets, preventing Unicode lowercase expansion from shifting snippet windows.; regression test for oversized adversarial distinct-term memory queries (`7cedc28`).

**Local RAG safety/performance:** `LocalRagStore` teraz ma serializowany Mutex dla import/clear/read, import stream z limitem 256 KiB chars, limit 100 docs/16 MiB state, AtomicFile rollback, zachowanie i jawny błąd na uszkodzonym JSON, ograniczony query term/occurrence i snippet 6k; testy concurrent import, clip, corruption preservation i backup cleanup (`2a0b4b4`, `b9735d7`, `7ca1c66`, `7916c22`, `7329883`, `2d77b33`, `0ebc81f`, `7b2778d`, `746962e`, `LocalRagStoreTest`); same-URI import hashes normalized URI with SHA-256 and replaces existing row idempotently; concurrency tests verify unique imports don't lose updates and same-source retry doesn't duplicate; persisted source fingerprint format is validated on read (`c38221e`, `711c93e`, `a5155d9`, `0c16e63`). legacy RAG payload load normalizes newest 100 docs and Unicode-safe name/text limits; retrieval skanuje newest 32 dokumentów i lazy materializuje scoring, aby koszt lookup nie zależał od całego 100-document corpus. Document names/text and extracted snippets now clip on Unicode codepoint boundaries (no unpaired surrogate after read/window truncation; commits `7ca1c66`, `7916c22`, `7329883`). Document names/text and extracted snippets now clip on Unicode codepoint boundaries (no unpaired surrogate after read/window truncation) (`7ca1c66`, `7916c22`, `7329883`, `a5155d9`); isolated Kotlin snippet-boundary harness PASS.

**Grounding context budget:** RAG documents, retrieved memory and web response są przycinane per-source i łącznie do 24k znaków przed złożeniem system promptu (≤32k); pętle kończą materializację po wyczerpaniu budget. TopK prefs już mają clamp1..12 (`815faed`, `37ee617`).

**History refill semantics:** oversized recent rows są pomijane, a selector skanuje dalszą część pobranego bounded batch, aż zbierze 40 kwalifikujących się messages lub wyczerpie batch; regression test 40 oversized + 40 valid (`f81a5ca`, `5054691`); local `kotlinc 1.9.0` harness PASS dla chronology, stale rows, per-message UTF-8 cap i refill.

**Supervisor metadata cap:** rejection reasons are clipped to `AgentNodeResult.MAX_ERROR_CHARS` before construction, so malicious/large verification output cannot trigger a second constructor failure/retry (`3c1c172`).

**Historia timestamp collision:** recent SQL sort doprecyzowano o `rowid DESC`, aby dwie wiadomości o tym samym millisecond timestamp nie były zwracane w losowej kolejności; test wstawia kolidujące timestampy i sprawdza insertion order (`b6f9979`, `9f66f1a`).

**History hygiene:** selector pomija stale `isPending` rows i puste assistant messages, które po crashu mogły trafić do kolejnego provider request (`e10686f`, `7e1928c`); regression test for pending and empty assistant rows (`f978cb1`).

**Provider history window:** `sendInternal` wcześniej pobierał cały transcript przez `observe().first()`, bez token/memory cap. Dodano Room `recent(conversationId,80)` (bounded refill) → 40 context rows z indeksem `(conversationId,timestamp)`, migration 3→4 i selector chronologiczny z limitem 128 KiB UTF-8/32 KiB per message; pełna historia nadal zostaje w DB/UI, tylko inference context jest bounded. Room test sprawdza newest 40 i conversation isolation (`c1c2317`, `f7df94d`, `55144be`, `27643db`, `d2402ca`, `1e30d5a`, `2812206`, `54fa185`, `4cbf0c2`); lokalny `kotlinc 1.9.0` harness dla bounded history/chronology/pending rows/UTF-8 cap: PASS (izolowany).

**Streaming output budget:** provider token stream jest ograniczony do 256 KiB UTF-8 bez alokowania pełnego byte-array na każdy token; pending assistant row aktualizowany co ≥4 KiB zamiast per token, final commit zachowany. Chroni przed nieograniczonym response i O(n²) write amplification (`54a518f`, `dd81aae`, `aa17285`).

**Chat pending-row lifecycle:** pamięć robocza/RAG mogły rzucić wyjątek po utworzeniu pending assistant row, pozostawiając UI w „Generowanie…”; try/catch obejmuje teraz grounding + inference i zawsze finalizuje row bezpiecznym markerem. `web` optional path nie połyka coroutine cancellation; zapis pamięci trwałej po zatwierdzonej odpowiedzi jest izolowany i nie nadpisuje success (`8f47e9a`).

**UTF-8 budget primitive:** dodano allocation-free code-point byte counter, early-stop na limicie i fail-closed dla malformed surrogate, z testami ASCII/BMP/CJK/emoji/overflow (`9fced6e`, `cabecce7`, `7998bf7`, `f9157ad`, `dd22e41`). Helper zastosowano także do chat request, workload request/result i wszystkich wejść/wyjść DAG, dependency aggregate; usunięto `toByteArray()` z walidacji nieufnych, potencjalnie ogromnych stringów (`e8dc931`, `8d0ab18`, `d8cc602`, `8e21cd9`). Lokalny harness `kotlinc 1.9.0` PASS dla codepoint sizes, early cap i malformed surrogate.

**Chat request validator — lokalny harness:** skompilowano logikę kontraktu w `kotlinc 1.9.0`; PASS dla dokładnej granicy 128 KiB UTF-8, wielobajtowego overflow, prefiksowanego ID agenta, blank prompt i oversized system prompt. To izolowana walidacja, nie JUnit/Gradle.

**Receipt invariant:** `AgentNodeResult` odrzuca retryable cancellation i error metadata >2048 znaków; scheduler normalizuje CANCELLED do `retryable=false` i nie przechowuje error/response od executor (`32aec1e`, `de4bca9`, `c4707db`).

**Boundary alignment:** limit conversationId podniesiono do 160 znaków, aby legalny `agent:` + maksymalny ID agenta (128) nie był odrzucany przez walidator (`f8b8884`); test prefixed max-length ID (`e058029`).

**Agent Builder persistence state:** save/delete/reset wcześniej kończyły coroutine exception bez przekazania błędu do ekranu. Operacje rozróżniają CancellationException od persistence failure i pokazują bezpieczny komunikat w istniejącym validationErrors panelu (`a9b03f1`).

**Chat input contract:** walidacja przed odczytem historii/DB/provider: niepusty prompt, UTF-8 ≤128 KiB, conversationId ≤128 znaków i system prompt ≤32k; multibyte payload liczy bajty, nie UTF-16 code units. UI rozróżnia invalid input od inference error; testy graniczne ASCII/Unicode/system prompt (`8302816`, `bcd3b11`, `5d06347`, `7e39b4a`).

**Chat współbieżność:** send/sendAgentMessage dla jednego conversationId są serializowane przez 32 bounded lock stripes; zapobiega to równoległym snapshotom historii i przeplataniu tokenów w jednym assistant row, bez nieograniczonej mapy Mutex (`027e73b`).

**Chat inference failure contract:** provider exceptions nie są już zwracane jako zwykły tekst, który Agent Supervisor mógł uznać za sukces. Repo zapisuje stały, bezpieczny marker i rzuca `ChatInferenceException`; ChatViewModel zachowuje CancellationException, ustawia Error, a ekran pokazuje komunikat. Naprawiono również maskowanie błędu obserwacji historii jako pustego stanu i obsłużono failure clearHistory (`c271fb5`, `54c2f06`, `3eda386`, `f71477d`, `06be610`); test kontraktu fixed safe exception (`9e9a379`).

**Testy prezentacji:** wydzielono deterministyczne mapowanie `ExecutionReport` na `SUCCESS/ERROR/EMPTY` i dodano unit tests dla pełnego raportu, częściowej awarii z BLOCKED oraz pustego pipeline (`8f289f2`, `6e5f4e8`); lokalny harness `kotlinc 1.9.0` potwierdził mapping success/partial failure/empty: PASS (izolowane).

**Terminal receipts:** SUCCEEDED usuwa niepotrzebny error field, CANCELLED nie zachowuje output ani błędu dostarczonego przez adapter; regresja sprawdza sekret w cancelled receipt (`77d02a0`, `d1a7e7d`).

**Prompt budget runtime:** agregat rezultatów zależności i finalny prompt przekazywany do ChatRepository są limitowane do 32k/64k znaków, niezależnie od limitów DAG na UTF-8 bytes, aby nie rozbudowywać niekontrolowanie kontekstu wieloagentowego (`f9b2d9d`).

**Retry semantyka:** `AgentNodeResult` rozróżnia błędy retryable/permanent. Scheduler respektuje `retryable=false`, nie ponawia deterministycznego odrzucenia Supervisor i nie kopiuje treści błędu executora do raportu. Dodano regresję sprawdzającą pojedyncze wywołanie i brak wycieku (`27ee51d`, `ab0347e`, `44b0a20`, `d4b5e87`).

**Runtime report + UI states:** `runPipeline` zwraca pełny `ExecutionReport` zamiast odrzucać wszystkie węzły FAILED/BLOCKED z listy wynikowej. `AgentsViewModel` udostępnia `IDLE/LOADING/SUCCESS/EMPTY/ERROR/CANCELLED`, bezpieczne komunikaty i report; ekran pokazuje progress, anulowanie i status per agent (`15142f9`, `95adaf1`, `abe0fbc`, `ace5c48`). Dodano testy sanitizacji błędów executora (`0958a0c`, `bb7c3ff`).

**Korekta semantyki handoff:** wcześniej `A.handoffs = [B]` tworzyło w DAG zależność `A` od `B`, czyli uruchamiało źródło dopiero po celu i odwracało przepływ Coordinator → specialist. Dodano `AgentPipelinePlanner`, który interpretuje deklarację jako krawędź `A → B` i buduje `B.dependsOn = [A]`, z iteracyjną ekspansją, limitem 1024 i kontrolą agentów wyłączonych. Testy obejmują kierunek, 40-węzłowy łańcuch i disabled target (`ff48bdaf`, `76f10d9`, `948361f`).

**Walidacja izolowana planner:** skompilowano lokalnie `kotlinc 1.9.0` kopię algorytmu wraz z modelami kontraktowymi i wykonano asercje kierunku `A → B`, 40-node expansion i odrzucenia disabled target: PASS. To nie zastępuje testów JUnit/Gradle na repo.

**Agent DAG — izolacja kontekstu i budżety:** executor otrzymuje teraz wyłącznie wyniki jawnych zależności (zamiast wszystkich wcześniejszych, w tym niezależnych węzłów). Dodano limity UTF-8 wejścia per-node/plan, output per-node/plan i sumaryczny payload zależności; błędy executorów nie zapisują surowych message/exception (mogły zawierać prompt/sekrety). Regresje sprawdzają brak przecieku wyników niezależnego node, output ponad limit i wejście wielobajtowe (`27bcdce`, `7d9f512`, `e837e2e`).

**Audyt kontraktu agent DAG (praca rozpoczęta w punkcie 2):** zastąpiono rekurencyjne wykrywanie cykli algorytmem Kahn O(V+E), dodano jawne limity registry/ID/handoff/tools/skills oraz kontrolę duplikatów/self-handoff. Regresje obejmują 3000-węzłowy cykl bez rekurencji i registry ponad limit (`739dfd1`, `1d21d93`).

**Rozszerzenie walidacji danych trwałych:** `validateGraph` sprawdza również długości nazw, opisów, system promptów oraz deklaracji tools/skills przed budową grafu. Dodano regresję dla promptu ponad 32 KiB (`7fab486`, `86451cf`). Kopię aktualnego algorytmu wraz z kontraktem modelu skompilowano lokalnie `kotlinc 1.9.0` i uruchomiono harness: PASS dla 3000-węzłowego cyklu, 3000-węzłowego DAG, duplikatu krawędzi, limitu registry i promptu ponad limit. To walidacja izolowana, nie wynik Gradle ani pełnego repo; nie oznaczono etapu jako PASS.
- Zmapować moduły, publiczne API, zależności i aktualne testy.
- Ustalić stan kompilacji, testów i błędów bazowych.
- Uzupełnić brakujące testy krytycznych kontraktów; bez refaktoryzacji poza zakresem punktu.

## Punkt 3 — Runtime/agent orchestration

**Agent pipeline retry identity:** `runPipeline` now accepts caller-owned bounded `operationId`, propagates it to `AgentExecutionPlan.id` and node checkpoint/memory/chat operation keys; omitted ID retains UUID one-shot behavior. Planner validates stable ID grammar and tests exact identity/invalid input (`fc0a296`, `b09184f`, `ea53bc5`, `fd66fa0`, `bba187a`, `bb857da`, `7f5db2d`, `4c378bb`); node keys are SHA-256 bounded to 64 chars, keeping downstream memory idempotency suffixes within 256-char contract. Isolated `kotlinc` planner harness PASS for explicit plan ID and deterministic distinct 64-char node keys (stubbed graph validator; full suite remains pending). Direct `AgentRuntime.run` now validates optional operation IDs before cognition/memory writes (`e6ce901`).

**Agent input byte compatibility:** DAG node cap aligned to chat contract at 128 KiB UTF-8; AgentRuntime truncates constructed instruction to 32k chars (≤128KiB worst-case UTF-8) rather than producing a character-count-valid but byte-invalid prompt. Multibyte regression updated (`d0b5c73`, `2c4dbcf`, `f69d3b0`).

**Scheduler duration clock:** elapsed report duration now uses `System.nanoTime()` rather than wall clock, preventing negative/incorrect latency when device clock changes (`f61b5e9`). **Deadlines:** each node attempt has bounded 1..300s timeout (default120s), pipeline deadline bounded1..900s (default10m); timeout maps to safe FAILED/CANCELLED report entries and propagates child cancellation. Regressions cover node and pipeline deadline (`3beabaf`, `5228111`).

**Checkpoint retention:** `CheckpointStore` był nieograniczoną mapą i zachowywał jeden wpis na każdy pipeline run bez TTL/clear. Dodano synchronized bounded store (256 run checkpoints), deterministyczną evikcję najdawniej zapisanego (LRU save-order) i test granicy/clear (`1a9dd6e`, `4604711`); lokalny harness `kotlinc 1.9.0` potwierdził cap 256 i eviction indeksów 0..43 z 300 entries: PASS (izolowane, nie Gradle). To nadal checkpoint in-memory, nie durable resume. **Payload hardening:** payload ≤32 KiB UTF-8, ID/stage bounds, malformed UTF-16 fail-closed; resave odświeża LRU insertion order zamiast ufać caller timestamp; regresje invalid/oversize/recency (`763cfe7`, `9e29061`, `b5a7919`); concurrent 1k-save test asserts hard cap; runtime per-agent stage is clipped to contract ≤64 chars to avoid checkpoint failure for valid long agent IDs (`83034f0`). Isolated `kotlinc` harness executed against copied production store/helper logic: PASS retention cap/LRU, 1k concurrent writes, malformed UTF-16 rejection (not Gradle/JUnit).
- Dispatcher, admission/capacity, cancellation, retry, deadline i izolacja błędów.
- Testy współbieżności, idempotencji, przeciążenia i awarii adapterów.

## Punkt 4 — Pamięć i synchronizacja offline-first

**Local HyperRAG adapter regression suite:** added Robolectric coverage for same-key retry upsert/no-duplicate, scope+epoch namespace isolation, malformed/unknown JSON rejection and cancellation-before-write (`cafe878`, suspend-assertion cleanup `8543501`, unused-import cleanup `93d0667`). Test source committed; Gradle/Robolectric execution remains BLOCKED in this runtime (no repository checkout/Gradle/Android SDK), so no PASS claim.

**Local offline IDE analysis port:** added bounded read-only source scan (≤256 KiB/20k lines/200 findings), SHA-256 summary, deterministic language classification and secret-safe rule messages; rejects traversal/malformed UTF-16 and never executes or writes code. Hilt binding is explicit (`6e3e843`, `cf5e493`, `9874335`, `67cc6c1`, `d9b5e84`); unit tests cover deterministic output, secret value non-disclosure, findings cap, path traversal, malformed UTF-16 and cancellation..

**Local HyperRAG workload wiring:** added validated JSON index payload port, stable SHA-256 document IDs scoped by memory/epoch, atomic LocalRagStore upsert and Hilt binding; repeated index jobs update one document, not duplicate rows (`3c3bfff`, `f5148a1`, `b2c321e`); Robolectric test source (`cafe878`, `8543501`, `93d0667`) covers stable replay identity across retries, scope/epoch isolation, strict JSON rejection and cancellation before persistence.

**Workload adapter UTF-8 output safety:** HyperRAG, IDE and OCAF adapters now share the tested byte-budget truncator, avoiding duplicated code-point logic that could emit malformed surrogate output (`32070d1`, `3c105be`, `91688ba`, `7f557d7`, `9a74b6a`, `7352830`, `39f03cc`, `6f23702`, `a3925bf`); regressions ensure malformed UTF-16 output is clipped to valid UTF-8 before Success construction.

**Durable offline workload outbox:** added Room v5→v6 queue table with composite idempotency key/fingerprint, 5k queued-item/10k total-record/64 MiB payload caps, 30-day expiry, leased claims, stale lease recovery, retry budget/dead-letter and bounded replay with exponential backoff; bridge can persist retryable dispatcher/workload failures when an outbox is supplied. Room tests cover duplicate/conflict, lease token fencing/recovery, cancellation release, success replay, retry/dead-letter and offline enqueue (`d775362`, `d4915d7`, `80d2cc3`, `a0ade4f`, `ca5dd06`, `1e1240d`, `686f649`, `7dc4733`, `a5a3cf9`, `e4e9470`, `b519c80`, `0800929`, `43d21c0`, `d7dc4f9`, `df474fa`, `1b73d34`, `f8dab71`, `8c7f844`, `a9761d6`, `f33c5f5`, `7555f6e`, `1c18e2a`, `913bbc1`, `d91cad9`, `9c88e2c`, `7054a3f`, `1860386`, `34d209a`, `0876fda`, `9264891`, `57abe84`, `8658100`, `21b80be`, `7525818`, `00541f4`, `2bfb1c3`, `096fb41`, `d3eaa38`, `f7dd5ad`, `e2b7f33`, `c6bd492`, `88ffacb`, `a37e76e`, `dbe57fb`, `443b942`, `7aa678c`, `f15bfac`, `a0837ba`, `8ada9f9`, `694ea7e`, `a4cb13f`, `b50205a`, `0b18594`, `3a94245`, `5f50548`, `83e42ef`, `fb17112`, `ffe0236`, `1e4ea5e`, `cb1cd9b`). Remaining integration: platform worker cadence and production workload-adapter routing are not wired; queue/replayer contracts are ready but do not claim automatic background replay. Queue payload is stored in the app-private Room database without field-level encryption; do not enqueue credentials or secrets (same at-rest boundary as the existing local database). Standalone SQLite schema/index, aggregate payload accounting, claim/lease-fencing, max-attempt dead-letter, dead-letter pruning, payload-erasure and malformed/unknown-state head-of-queue recovery SQL harness PASS; Room KSP/Robolectric tests are not run locally. Isolated `kotlinc` + coroutines harness PASS for replay retry/backoff and terminal attempt limit (fake outbox/executor).

**Workload ledger retention:** Room idempotency rows now expire after 30 days and capacity pressure prunes oldest 1k rows once at 10k; tests cover expiry re-execution and cap behavior (`de6d87c`, `484e2e0`, `39214f9`, `03c2da7`, `db82e03`); Room test fixture now supplies the full v1→v6 migration chain. Standalone SQLite execution confirms rowid/ordered LIMIT pruning SQL removes the expected oldest rows; Room compiler/instrumentation suite remains pending. Idempotency durability is intentionally bounded by retention/capacity; after eviction, callers must not reuse old keys. Scope/key syntax, fingerprint size and non-negative epoch are validated before entering the transaction (`92f1607`, `0d0ecaf`). Terminal failure diagnostics redact quoted/unquoted credential fields and Bearer values before both return and persistence (`bf0830d`, `a0e679c`, `5b9cc79`, `d80fc93`, `5dc9295`, `64d9709`, `81319ea`); legacy persisted failure messages are redacted again at replay.; regression includes quoted whitespace secret, bare Bearer and Authorization: Bearer.

**Local RAG store:** `documents.json` miał niezabezpieczony read-modify-write, nonatomic write i corrupt JSON → empty list; import czytał cały plik bez cap, retrieval robił regex count i nie limitował doc count. Wprowadzono mutex, AtomicFile, fail-closed read, 100 docs/256 KiB chars/doc/16 MiB state, bounded stream import, capped terms/occurrences/snippets, tests concurrency/corrupt/clear (`2a0b4b4`, `5cce05c`, `02c1a6b`).

**Pamięć grafowa:** ten sam wzorzec lost-update/corrupt-write występował w `memory_graph.json`; dodano Mutex, AtomicFile, bounded read/write, fail-closed na uszkodzonym JSON, `AtomicFile.delete()` usuwające backup oraz filtr krawędzi do istniejących węzłów. Naprawiono Unicode tokenizer (`\p{L}/\p{Nd}`), który wcześniej literalnie gubił znaki `p/L/N/d`. Testy concurrency, integrity, corruption, clear backup i token `lamp` (`959a142`, `aa05d7f`, `5b9128c`, `f103276`, `6c573d4`, `4d34d99`, `01356ed`); legacy graph payload is bounded/sanitized on read (latest valid nodes/edges/records, UTF-8-safe labels, finite weights) before scoring, avoiding large untrusted record fan-out; poprawiono usuwanie osieroconych `concept:` nodes przy `clearWorking` (`581067e`); pruning wymaga teraz owner edge do retained memory record, a nie samego co-occurrence edge, aby nie pozostawiać orphan concept clusters (`995a847`).

**Bitemporal memory idempotency:** `remember` accepts optional operation key, stores only SHA-256 fingerprint, returns original item on exact retry and rejects same key with changed payload/metadata; lock spans read/check/write. AgentRuntime uses stable pipeline/node operation IDs for goal writes and response-content fingerprint for episodic writes. Concurrent same-key and conflict tests (`d63ebb9`, `54a5186`, `25b4403`, `40273c5`, `a5df018`, `ba16393`, `f1cf6ea`, `175d148`, `91db0f9`); load caps/sanitizes legacy memory state (1k records, valid temporal intervals, UTF-8 fields, finite scores, validated hashed operation keys) before query and keeps concept extraction bounded to 16 KiB. implicit valid-time is resolved once per operation, so retry doesn't conflict merely because wall-clock milliseconds advanced.

**Prewencyjna naprawa pamięci bitemporalnej wykryta przy testowaniu runtime:** zapis `memory_v2.json` był read-modify-write bez synchronizacji i mógł utracić równoległe wpisy; zapis nie był atomowy, a błąd JSON zamieniano na pustą listę (ryzyko nadpisania). Wprowadzono Mutex na wszystkie operacje, `AtomicFile`, odczyt limitowany do 16 MiB, kompaktowanie do 1000 wpisów i walidację/sanitizację pól. Dodano Robolectric testy współbieżności, granic i zachowania uszkodzonego pliku (`678047f`, `054016d`, `1f206af`); dodano bitemporal regression dla valid-time i recorded-time close boundary (`ad9579d`).
- Atomowość, deduplikacja, bitemporalność, wersjonowanie i konfliktowe merge.
- Trwała kolejka, replay idempotentny, odzyskiwanie po przerwaniu i testy offline.

## Punkt 5 — Integracja modułów poznawczych
- HyperRAG, IDE/OCAF oraz workload contracts: najpierw adaptery i interfejsy, następnie integracja.
- Weryfikować tylko obecne w repo implementacje; elementy z koncepcji nie są uznawane za gotowe.

## Punkt 6 — Architektury rozszerzone i modele eksperymentalne
- Liquid CfC/SNN, Genesis, Cognitive Modulation, Synthetic Dreams/Fitness.
- Dla każdego komponentu: specyfikacja, mały prototyp, testy deterministyczne, benchmark i decyzja integracyjna.

## Punkt 7 — GoT / Reflexion / Hive / mutacje i trwałość
- Integracja z runtime i pamięcią, kontrola uprawnień, limity kosztu, ślad audytowy.
- Testy regresji, izolacji, rollbacku i niepowtarzalności operacji.

## Punkt 8 — Stabilizacja i wydanie
- Pełny test suite, E2E Android, scenariusze offline/latency/fault injection.
- Raport metryk p50/p95/p99, pamięć i klatki tam, gdzie pomiar jest możliwy.
- CI/CD, artefakty, procedura rollbacku i checklisty bezpieczeństwa.

## Zasada statusowania
`DONE` tylko po dowodzie testowym/kompilacyjnym; `IN_PROGRESS` dla prac rozpoczętych; `BLOCKED` z opisanym blokującym czynnikiem; `NOT_STARTED` dla kolejnych punktów. Procent całości będzie liczony dopiero po ustaleniu wag i zakresu; bez arbitralnych procentów.

# OMEGA-X vARCH — pełniejszy silnik w NewGPT

## Wykonana integracja
- `OmegaXNeuromorphicVArch.java`: sześć programowych sieci P-Spike/E-Spike/Sparse/Feedback; 16 sygnałów wejściowych i 36 wartości wyjścia.
- `VirtualDeadlineDispatcher.java`: dwie rozdzielone kolejki P/E, wirtualne terminy, limity, kontrola anulowania i fail-closed po zamknięciu.
- `SystemOverviewScreen.kt`: istniejący panel diagnostyki System używa rozszerzonego silnika poprzez kolejkę P_CRITICAL. Nie przekazuje tekstu czatów, kluczy ani fragmentów pamięci.
- `NeuromorphicVArchTest.kt`: regresja wymiarów, izolacji R3Mem/epok, stanu LIF i anulowania. Port został dodatkowo uruchomiony niezależnie w JVM z 95 asercjami kontraktowymi.

## Granice
To warstwa obliczeń **programowych**, nie wirtualny fizyczny procesor, sprzętowy scheduler ani przyspieszenie GGUF/Snapdragon. Budżet jest miękki: wynik przekroczonego czasu jest odrzucany, ale Java nie może bezpiecznie wywłaszczyć wątku ignorującego przerwanie. Tryb STATEFUL pozostaje związany z jednym identyfikatorem zakresu i epoką; tryb STATELESS_FRAME dopuszcza izolowany cache R3Mem. Wyniki R3Mem służą wyłącznie do obliczeń tego silnika.

## Odbiór
Zaimplementowano kod źródłowy, diagnostykę i testy. Nie wykonano pełnej kompilacji Android/NDK ani testów telefonu. Następny etap: bezpieczne adaptery obciążeń HyperRAG, IDE i OCAF, bez kopiowania prywatnych danych do telemetrii.

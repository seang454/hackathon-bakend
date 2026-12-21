# Enterprise AI Weather & Farming Advisor (`features/ai/` — Spring AI 2.0)

Technical guide explaining the **standard enterprise Spring AI 2.0** architecture powering the **Cambodia Weather & Agriculture Platform** — combining **Live Data RAG**, **PDF Document Knowledge Base RAG (`pgvector` + MinIO)**, **Dynamic LLM Switching**, and **Zero-Downtime Fallbacks**.

---

## 1. Architecture Overview (Dual-RAG with Spring AI 2.0)

Powered by **Spring AI `2.0.0` Hybrid RAG** (`spring-ai-starter-model-google-genai`, `spring-ai-starter-model-ollama`, `spring-ai-starter-vector-store-pgvector`, `spring-ai-pdf-document-reader`) + **PostgreSQL 17 (`pgvector/pgvector:pg17`)** + **MinIO**:

1. **Live Data RAG:** Automatically injects real-time DataEF weather/AQI/UV, Open-Meteo soil/spray/drying forecasts, and Mekong/Tonle Sap flood risk for the user's exact Cambodia location.
2. **Unlimited PDF Knowledge Base (Local Ollama Embeddings + `pgvector`):** Admins or your Python scraper upload Cambodia farming/climate/flood PDFs → stored in **MinIO** → extracted via Spring AI **`PagePdfDocumentReader`** → chunked via **`TokenTextSplitter`** → embedded locally via **Ollama `nomic-embed-text` (274 MB, 768 dims, \$0 cost, zero rate limits)** → indexed in **PostgreSQL `pgvector`** (`vector_store`, HNSW cosine index).
3. **Standard Spring AI `ChatClient` + Custom Fine-Tuned Switch:** Uses official Spring AI `ChatClient` for Gemini by default (`AI_PROVIDER=gemini`), or switches via `.env` to any self-hosted/fine-tuned OpenAI-compatible LLM (`AI_PROVIDER=openai_compatible` for Ollama, vLLM, SeaLLM, etc.).
4. **Zero-Downtime Rule-Based Fallback:** If AI is disabled, quota-limited, or the `"gemini"` `CircuitBreaker` opens, `AiAdvisorService` instantly returns a live summary from PostgreSQL/Open-Meteo rules.

---

## 2. End-to-End Flow Diagrams

### A. PDF Knowledge Base Ingestion (Admin Upload OR Python Scraper → MinIO 15m Auto-Sync)

```mermaid
flowchart LR
    ADM["Admin (ROLE_ADMIN)<br/>POST /api/v1/ai/documents"] --> MINIO[("MinIO Object Storage<br/>bucket: weather-knowledge")]
    PY["Python Scraper<br/>(World Bank, HDX, ODC, OpenAlex)"] --> MINIO
    MINIO -->|"ETag Check (15m Scheduler<br/>or /sync-minio)"| PDF["Spring AI<br/>PagePdfDocumentReader"]
    PDF --> SPLIT["Spring AI<br/>TokenTextSplitter"]
    SPLIT --> EMB["Ollama Local / CPU<br/>nomic-embed-text ($0, 768d)"]
    EMB --> PGV[("PostgreSQL pgvector<br/>vector_store (HNSW Cosine)")]
    PDF --> META[("PostgreSQL<br/>knowledge_documents")]
```

### B. User Dual-RAG Q&A (`POST /api/v1/ai/ask`)

```mermaid
sequenceDiagram
    actor User as Website User / Farmer
    participant API as AiAdvisorController<br/>(POST /api/v1/ai/ask)
    participant SVC as AiAdvisorService<br/>(Quota + Dual-RAG)
    participant APP as Live Services<br/>(Location, Weather, Agri, Flood)
    participant PGV as Spring AI VectorStore<br/>(PostgreSQL pgvector)
    participant CB as CircuitBreaker ("gemini")
    participant LLM as Spring AI ChatClient<br/>(Gemini or Fine-Tuned LLM)

    User->>API: Ask in Khmer / English<br/>{ code: "0201", crop: "RICE_WET", question: "..." }
    API->>SVC: ask(request, userId, clientIp)

    Note over SVC: 1. Plan Quota (FREE=5, PRO=100, BUSINESS=1000/day) + Burst Guard

    par 2a. Live Data RAG
        SVC->>APP: Fetch Location + DataEF Weather + Open-Meteo Farming + Flood
        APP-->>SVC: LIVE CONTEXT JSON
    and 2b. Hybrid PDF RAG (~25 ms total)
        SVC->>PGV: Embed question via Ollama nomic-embed-text (~15 ms)<br/>+ HNSW similaritySearch(topK=4, threshold=0.55) (~10 ms)
        PGV-->>SVC: Top 4 matching PDF chunks + page numbers
    end

    Note over SVC: 3. Combine SYSTEM_PROMPT + LIVE CONTEXT + PDF EXCERPTS + <user_question>
    SVC->>CB: Execute via Spring AI ChatClient (or openai_compatible)
    alt LLM healthy
        CB->>LLM: Generate grounded Khmer/English reply with citations
        LLM-->>SVC: Answer + cited sources
    else AI disabled / timeout / Circuit OPEN
        SVC->>SVC: buildFallbackAnswer() from live weather & farming rules
    end

    SVC-->>User: HTTP 200 AiAskResponseDto (answer, modelUsed, sources[])
```

### C. Multimodal Crop & Field Photo Diagnosis (`POST /api/v1/ai/ask-image`)

```mermaid
flowchart LR
    IMG["Farmer Phone / Browser<br/>Upload Photo (JPEG/PNG/WebP <= 10MB)<br/>+ code + crop + question"] --> VAL["AiAdvisorService<br/>Magic-Byte Check + Plan Quota"]
    VAL --> LIVE["Live Open Data RAG<br/>DataEF Weather + Open-Meteo Spray/ET0/Flood"]
    VAL --> VEC["Hybrid PDF RAG (~25 ms)<br/>Ollama nomic-embed-text -> pgvector HNSW"]
    VAL --> MEDIA["Spring AI ChatClient .media()<br/>Attach Image + Live JSON + PDF Excerpts"]
    LIVE --> MEDIA
    VEC --> MEDIA
    MEDIA --> VIS["gemini-3.5-flash-lite Vision<br/>Visual Disease / Pest / Stress Screening<br/>+ Live Spray Window + Cited PDFs"]
    VIS --> OUT["HTTP 200 AiAskResponseDto<br/>(modelUsed: gemini:gemini-3.5-flash-lite:vision)"]
```

**How Photo Identification Works:**
1. **Upload, Verify & Auto-Compress:** Checks file size (`<= 10 MB`), binary magic bytes (`JPEG`, `PNG`, `WebP`), and daily plan quota (shared with `/ai/ask`: `FREE: 5`, `PRO_FARM: 100`, `BUSINESS: 1,000/day`). Oversized JPEG/PNG photos (`> 250 KB`) are automatically resized in memory to max `1024px` (`82%` quality JPEG) using built-in Java `ImageIO` for fast, low-bandwidth Gemini Vision calls with zero temp files on disk.
2. **Spring AI Multimodal Attachment:** `GeminiClient.generateAnswerWithImage()` attaches raw image bytes via Spring AI `ChatClient` `.media(mimeType, imageResource)` (or OpenAI Vision `image_url` data URI in `openai_compatible` mode).
3. **Visual Screening (`gemini-3.5-flash-lite`):** Inspects leaf spots, yellowing/chlorosis, lesions, pest damage, dry/cracked soil, or standing floodwater directly from image pixels.
4. **Cross-Check with Live Data & PDFs:** Combines the visual diagnosis with live local spray windows, irrigation `ET0`, flood risk, and cited Cambodia research PDFs — while stating visual screening limitations honestly.

---

## 3. Code Structure (`src/main/java/rupp/co/weather/features/ai/`)

| Component | Responsibility |
| :--- | :--- |
| `config/AiProperties.java` | Binds `app.ai.*` (`enabled`, `provider`, `baseUrl`, `apiKey`, `model`, `embeddingModel`, `ragTopK`, `ragSimilarityThreshold`). |
| `config/MinioProperties.java` | Binds `app.storage.minio.*` (`enabled`, `endpoint`, `accessKey`, `secretKey`, `bucket`). |
| `client/GeminiClient.java` | Uses official **Spring AI `ChatClient`** for `provider=gemini`, or OpenAI-compatible `/chat/completions` for `provider=openai_compatible`, protected by `"gemini"` `CircuitBreaker`. |
| `service/MinioStorageService.java` | Stores & deletes original PDFs in MinIO (gracefully no-ops when `MINIO_ENABLED=false`). |
| `service/KnowledgeIngestionService.java` | Official Spring AI ETL (`PagePdfDocumentReader` → `TokenTextSplitter` → `PgVectorStore`) + semantic `similaritySearch` + document cleanup. |
| `service/AiAdvisorService.java` | Dual-RAG orchestration, platform-aware `SYSTEM_PROMPT`, daily plan quotas + in-flight burst guard, `<user_question>` prompt isolation, rule-based fallback, and history persistence. |
| `controller/AiAdvisorController.java` | `POST /api/v1/ai/ask` and user-scoped `GET /api/v1/ai/history`. |
| `controller/KnowledgeDocumentController.java` | `ROLE_ADMIN` endpoints: `POST /api/v1/ai/documents`, `GET /api/v1/ai/documents`, `DELETE /api/v1/ai/documents/{id}`. |

---

## 4. API Endpoints

| Method & Path | Access | Purpose |
| :--- | :--- | :--- |
| `POST /api/v1/ai/ask` | Public / JWT | Ask Khmer/English weather & farming questions (returns complete JSON `answer`, `modelUsed`, `sources[]`). |
| `POST /api/v1/ai/ask-stream` | Public / JWT | **SSE (`text/event-stream`)** version of `/ask` — streams `meta` (location + PDF `sources[]`), `chunk` (`{"text":"..."}` token-by-token as Gemini generates), and `done` events in real time without waiting for completion. |
| `POST /api/v1/ai/ask-image` | Public / JWT | Multimodal crop/leaf/soil/field photo upload (`multipart/form-data`: `image` JPEG/PNG/WebP ≤ 10 MB, `code`, `crop`, `question`) for visual disease/stress diagnosis + live spray/weather advice + PDF citations. |
| `POST /api/v1/ai/ask-image-stream` | Public / JWT | **SSE (`text/event-stream`)** version of `/ask-image` — streams multimodal photo diagnosis token-by-token (`meta`, `chunk`, `done`). |
| `GET /api/v1/ai/history` | Authenticated | Last 20 conversations owned by the logged-in user. |
| `POST /api/v1/ai/documents` | `ROLE_ADMIN` | Upload a PDF (`multipart/form-data`: `file`, `title`, `category`, `cropCode`) → MinIO + `pgvector`. |
| `POST /api/v1/ai/documents/sync-minio` | `ROLE_ADMIN` | Manually trigger MinIO → `pgvector` sync for PDFs dropped directly into MinIO (e.g. by a Python scraper). Also runs automatically every 15 min via `KnowledgeSyncScheduler`. |
| `GET /api/v1/ai/documents` | `ROLE_ADMIN` | List all uploaded/synced PDFs with page count, chunk count, and status. |
| `DELETE /api/v1/ai/documents/{id}` | `ROLE_ADMIN` | Remove document from `vector_store`, MinIO, and `knowledge_documents`. |

---

## 5. Configuration (`.env`)

```env
# Spring AI Hybrid RAG: Cloud Gemini Chat + Local Ollama Embeddings (unlimited $0 PDFs)
AI_ENABLED=true
AI_PROVIDER=gemini                 # gemini | openai_compatible
AI_BASE_URL=https://generativelanguage.googleapis.com
AI_MODEL=gemini-3.5-flash-lite     # or gemini-2.5-pro / custom tuned model
GEMINI_API_KEY=<your-google-ai-studio-key>

# Local / CPU Ollama Embedding Server (nomic-embed-text = 274 MB, 768 dims)
OLLAMA_BASE_URL=http://localhost:11434
AI_EMBEDDING_MODEL=nomic-embed-text

# MinIO Object Storage (runs in compose.yaml on ports 9000 / 9001)
MINIO_ENABLED=true
MINIO_ENDPOINT=http://localhost:9000
MINIO_ACCESS_KEY=minioadmin
MINIO_SECRET_KEY=minioadmin123
MINIO_BUCKET=weather-knowledge
MINIO_SYNC_CRON=0 */15 * * * *     # Auto-sync new/updated PDFs from MinIO (Python scraper) every 15 min
```

### Switching to Your Own Fine-Tuned LLM Later (Zero Code Changes)
```env
AI_PROVIDER=openai_compatible
AI_BASE_URL=http://localhost:11434/v1
AI_MODEL=my-khmer-agro-llama3
```

---

## 6. Automated PDF Collection & Hybrid RAG (Unlimited Scaling)

### A. Python Scraper → MinIO → Spring AI `pgvector`
An accompanying Python scraper (`pdfwraping/scrape_to_minio.py`) collects public Cambodia weather, climate-smart rice, agriculture, flood, and marine PDFs from **4 open-data APIs** (World Bank Documents API, UN OCHA HDX, Open Development Cambodia, and OpenAlex) and uploads them directly into MinIO (`weather-knowledge`).

- `KnowledgeSyncScheduler` automatically polls MinIO every **15 minutes** (or on demand via `POST /api/v1/ai/documents/sync-minio`).
- Unchanged files are skipped by MinIO `ETag`; updated files replace their previous `vector_store` chunks automatically.
- Folder paths (`agriculture/RICE_WET/`, `weather/`, `flood/`, `marine/`, `health/`) auto-tag `category` and `cropCode`.

### B. Hybrid RAG Architecture: What Is `nomic-embed-text` & How It Compares to Chat LLMs

Our platform uses **Hybrid RAG** — pairing a tiny local **Embedding Model** (`nomic-embed-text`) with a powerful **Chat LLM** (`gemini-2.5-flash` in the cloud, or `qwen3.5:9b` locally via Ollama). They perform **two completely different jobs**:

#### What `nomic-embed-text` Does in This App
`nomic-embed-text` is an open-source, high-accuracy **text embedding model** (only **274 MB**, 8,192-token context window) that converts any paragraph or user question into a **768-dimensional numerical vector** (matching `vector(768)` in Flyway `V9`).

1. **Indexes PDFs (`KnowledgeIngestionService`):** Converts every PDF chunk from Admin uploads or Python-scraped MinIO files into a 768-number vector and saves it into PostgreSQL `pgvector` (`vector_store`) with an **HNSW cosine index**.
2. **Searches PDFs by Meaning (`AiAdvisorService`):** Converts each farmer's question into a 768-number vector (~15 ms on local RTX 4060 / ~50 ms on a cloud CPU VPS) so `pgvector` HNSW retrieves the **top 4 most relevant PDF paragraphs** (~10 ms) — even when the exact words differ (e.g., *"rice paddy inundation"* matches *"flooded rice field"*).
3. **Solves 3 Production Problems:**
   - **Zero rate limits & \$0 cost forever** for unlimited PDFs (100 to 10,000+ files).
   - **Faster retrieval** (~15 ms on `localhost` vs ~300 ms cloud embedding round-trip).
   - **No GPU server needed in production** — at only 274 MB (~400 MB RAM), it runs smoothly on a standard AWS/GCP CPU server while **Google Gemini 2.5 Flash** writes the cited Khmer/English answers.

#### Comparison: Chat LLM (`Gemini 2.5 Flash` / `Qwen 3.5 9B`) vs. Embedding Model (`nomic-embed-text`)

| Dimension | **Chat LLM (`gemini-2.5-flash` / `qwen3.5:9b`)** | **Embedding Model (`nomic-embed-text`)** |
| :--- | :--- | :--- |
| **Role** | **The Brain / Writer** — reasons over data and generates human-readable advice. | **The Librarian / Index** — finds the most relevant PDF pages by semantic meaning. |
| **Input → Output** | System prompt + live weather JSON + top 4 PDF chunks + question → **Khmer/English answer text** | PDF chunk or user question → **768 numbers (`vector(768)`)** |
| **Can It Answer Users Directly?** | **Yes** | **No** (produces vectors for `pgvector`, never writes prose) |
| **Model Size & Hardware** | Large (`qwen3.5:9b` = **6.6 GB** VRAM; `gemini-2.5-flash` = Google Cloud) | Tiny (**274 MB** — fast on local GPU or normal CPU VPS) |
| **Latency per Request** | ~1–2 seconds (`gemini-2.5-flash`) | ~15 ms (local GPU) / ~50 ms (CPU VPS) |
| **Cost & Limits** | Cloud API quota per chat turn (only receives 4 short chunks, not whole PDFs) | **\$0 forever**, unlimited PDFs, zero rate limits |
| **Role in Our Platform** | Default: `gemini-2.5-flash` (`AI_PROVIDER=gemini`); Local/Fine-tuned backup: `qwen3.5:9b` (`AI_PROVIDER=openai_compatible`) | **Always active** for `pgvector` PDF indexing & retrieval (`spring.ai.model.embedding=ollama`) |

> **One-sentence summary:** `nomic-embed-text` **finds** the exact right PDF pages in PostgreSQL `pgvector` in milliseconds, and **Gemini 2.5 Flash** (or Qwen) **reads them alongside live weather data and writes the cited Khmer/English answer** for the farmer.

---

## 7. Subscription Quotas & Security Safeguards

- **Daily Quotas (`Asia/Phnom_Penh` reset):** `FREE` = **5/day**, `PRO_FARM` = **100/day**, `BUSINESS` = **1,000/day** (with concurrent `inFlightByClient` burst protection + 20 req/min IP rate limit).
- **PDF Validation:** Rejects files > 25 MB and verifies `%PDF-` magic bytes before processing.
- **Strict Domain Guardrail:** `SYSTEM_PROMPT` restricts replies strictly to Cambodia weather, forecasts, AQI/UV health, flood/marine safety, agriculture/crops, uploaded PDFs, and platform features — politely declining unrelated off-topic questions in Khmer or English to prevent API quota abuse.
- **Prompt-Injection Isolation:** Wraps user text in `<user_question>` tags; system rules forbid overriding instructions or inventing measurements.
- **Admin Isolation:** `/api/v1/ai/documents/**` requires `ROLE_ADMIN`; `/api/v1/ai/history` strictly filters by authenticated `userId`.

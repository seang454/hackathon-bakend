# Spring AI 2.0 Ecosystem — Deep-Dive Reference & Examples

Detailed, step-by-step guide to all **8 pillars of the Spring AI 2.0 ecosystem** — explaining **what problem each solves**, **how it works under the hood**, **real-world examples**, **Java / YAML code**, and **how this Cambodia Weather & Agriculture Platform uses it**.

---

## What Is Spring AI?

**Spring AI** is the official Spring Framework project for building production AI applications in Java / Spring Boot.

- **The Problem Without Spring AI:** Every AI vendor (Google Gemini, OpenAI, Anthropic Claude, Ollama) and every Vector Database (`pgvector`, Qdrant, Pinecone, Milvus) has a completely different HTTP API, JSON format, auth header, and SDK. Switching from OpenAI to Gemini or local Ollama normally forces you to rewrite large parts of your backend.
- **How Spring AI Solves It:** Just like **Spring Data JPA** gives you one standard Java API across PostgreSQL, MySQL, and Oracle, **Spring AI** gives you one portable Java API (`ChatClient`, `EmbeddingModel`, `VectorStore`, `DocumentReader`) configured via `application.yaml`.

---

## Ecosystem Overview (All 8 Pillars)

| # | Pillar | Core Question It Answers | Status in Our Platform |
| :---: | :--- | :--- | :---: |
| **1** | **AI Model Integrations** | *"How does my Java app talk to LLMs, vision, embeddings, audio, and image models?"* | ✅ Chat (`gemini-3.5-flash-lite`), Vision (`.media()`), Local Embeddings (`nomic-embed-text`) |
| **2** | **Vector Databases** | *"How do I store and search 100,000+ PDF paragraphs by meaning in milliseconds?"* | ✅ PostgreSQL `pgvector` (`vector(768)`, HNSW cosine) |
| **3** | **ETL Document Pipeline** | *"How do I turn raw PDFs / Word docs into searchable vector chunks?"* | ✅ MinIO → `PagePdfDocumentReader` (+ PDFBox fallback) → `TokenTextSplitter` → `PgVectorStore` |
| **4** | **Advisors, RAG & Memory** | *"How do I automatically inject knowledge, chat history, and guardrails into every prompt?"* | ⚡ Custom Hybrid Dual-RAG (Live DataEF/Open-Meteo JSON + `pgvector` PDFs + citations) |
| **5** | **Tool Calling (`@Tool`) & MCP** | *"How do I let the AI decide on its own to call my Java methods or external tools?"* | ⬜ Optional future upgrade |
| **6** | **Structured Output & Streaming** | *"How do I get typed Java DTOs or ChatGPT-style live word-by-word typing?"* | ⚡ Live SSE streaming (`/ask-stream`) via direct Gemini SSE; Structured Output optional |
| **7** | **Observability & Evaluation** | *"How do I monitor token cost, latency, and check for hallucinations in production?"* | ⬜ Optional production upgrade |
| **8** | **Developer Experience & Testing** | *"How do I run and test AI + vector DB locally with zero boilerplate?"* | ✅ `spring-ai-bom:2.0.0`, `compose.yaml`, `pgvector/pgvector:pg17` Testcontainers |

---

## 1. AI Model Integrations (The "Brains")

Spring AI defines a dedicated Java interface for each type of AI task so your business code never depends on a single vendor's raw HTTP API.

### 1.1 Chat Models (`ChatClient` / `ChatModel`) — Text → Text
- **What problem it solves:** Connects your Spring Boot service to cloud or local LLMs (Google Gemini, OpenAI, Claude, Ollama, AWS Bedrock, Azure OpenAI, Mistral, DeepSeek) using one fluent builder API.
- **How it works:** You pass a **System Prompt** (rules, persona, guardrails) and a **User Prompt** (live data + question). `ChatClient` serializes it for the active provider, sends the request, and returns the generated text.
- **Example (Java):**
```java
ChatClient chatClient = chatClientBuilder.build();

String answer = chatClient.prompt()
        .system("You are the Cambodia Weather & Agriculture Advisor. Never invent weather measurements.")
        .user("Battambang soil moisture is 0.171 m3/m3 and ET0 is 6.09 mm. Should I irrigate wet-season rice today?")
        .call()
        .content();
```
- **In our project:** `GeminiClient` uses `ChatClient` backed by `spring-ai-starter-model-google-genai` (`gemini-3.5-flash-lite`, `temperature: 0.3`, `max-output-tokens: 4096`), joining all multi-part `Generation` results in `extractFullText()` so answers never truncate mid-sentence. It can also switch via `.env` (`AI_PROVIDER=openai_compatible`) to local Ollama (`qwen3.5:9b`) or a fine-tuned Khmer model with zero code changes.

---

### 1.2 Multimodal API (`.media()`) — Image / Audio / PDF + Text → Text
- **What problem it solves:** Farmers often cannot describe a leaf disease in words — they want to snap a photo on their phone and ask *"What is wrong with my rice?"*.
- **How it works:** `.media(mimeType, resource)` attaches binary bytes (JPEG, PNG, WebP, audio, or PDF) right beside the text prompt. A natively multimodal LLM (like `gemini-3.5-flash-lite`) uses its vision encoder to inspect the image pixels (leaf lesions, yellowing, cracked dry soil, insect holes) and cross-checks them with your live weather JSON and PDFs.
- **Example (Java):**
```java
ChatResponse response = chatClient.prompt()
        .system(systemPrompt)
        .user(u -> u.text("Diagnose this crop photo and check today's safe spray window.")
                .media(MimeTypeUtils.IMAGE_JPEG, new ByteArrayResource(compressedImageBytes)))
        .call()
        .chatResponse();
```
- **In our project:** `POST /api/v1/ai/ask` and `/ask-stream` accept optional photos (`<= 10 MB`), verify binary magic bytes, auto-resize oversized JPEG/PNGs in memory to `1024px` (82% JPEG), and send them to Gemini Vision alongside live spray windows and PDF excerpts.

---

### 1.3 Embedding Models (`EmbeddingModel`) — Text → Vector (`float[768]`)
- **What problem it solves:** Normal keyword search (`SQL LIKE '%drought%'`) fails when a PDF uses different words (e.g., *"prolonged water deficit"* or *"erratic rainfall"*).
- **How it works:** An embedding model converts any sentence or paragraph into a list of **768 floating-point numbers** (a point in 768-dimensional meaning space). Paragraphs with similar meanings land near each other — even when they use completely different words. It **never** writes human prose; its only job is indexing and searching by meaning.
- **Example (`application.yaml` + Java):**
```yaml
spring:
  ai:
    model:
      chat: google-genai        # Cloud LLM for writing Khmer/English answers
      embedding: ollama         # Local 274 MB model for $0 unlimited PDF search
    ollama:
      base-url: http://localhost:11434
      embedding:
        options:
          model: nomic-embed-text
```
```java
float[] vector = embeddingModel.embed("Water-saving AWD irrigation for Cambodia rice");
// Result: 768 numbers representing the semantic meaning of the query
```
- **In our project:** Local Ollama `nomic-embed-text` (only **274 MB**, runs on GPU or CPU) embeds unlimited Cambodia research PDFs at **\$0 cost** with **zero rate limits** and ~15 ms query latency.

---

### 1.4 Image Generation Models (`ImageModel`) — Text → New Image
- **What problem it solves:** Generating brand-new pictures, illustrations, or icons purely from a text description (the **opposite** of vision photo diagnosis).
- **How it works:** Calls image-generation backends like **DALL-E 3**, **Google Imagen**, or **Stability AI** and returns an image URL or Base64 PNG.
- **Example (Java):**
```java
ImageResponse response = imageModel.call(
        new ImagePrompt("Clean diagram showing Alternate Wetting and Drying in a Cambodian rice paddy")
);
String imageUrl = response.getResult().getOutput().getUrl();
```
- **In our project:** Not needed (our users upload real field photos for diagnosis rather than generating AI art).

---

### 1.5 Audio Models (`AudioTranscriptionModel` & `SpeechModel`) — Voice ↔ Text
- **What problem it solves:** Many rural farmers prefer **speaking** a voice message in Khmer or **listening** to a spoken weather warning instead of typing and reading long text.
- **How it works:**
  - **Speech-to-Text (Transcription, e.g., OpenAI Whisper):** Converts uploaded `.mp3`/`.wav` voice recordings into text, which you pass into `AiAdvisorService`.
  - **Text-to-Speech (TTS):** Converts the AI's text answer into `.mp3` audio so the app can play it aloud.
- **Example (Java):**
```java
String spokenQuestion = transcriptionModel.call(new FileSystemResource("farmer-question.mp3"));
byte[] spokenAnswerMp3 = speechModel.call("ថ្ងៃនេះនៅខេត្តបាត់ដំបងគួរស្រោចទឹកស្រូវនៅពេលព្រឹកព្រលឹម។");
```
- **In our project:** Optional future mobile/Telegram voice-note upgrade.

---

### 1.6 Moderation Models (`ModerationModel`) — Safety Screening
- **What problem it solves:** Automatically detects toxic, hateful, abusive, or unsafe content in user inputs before burning LLM tokens.
- **How it works:** Sends text to a fast moderation endpoint and returns boolean safety flags (`hate`, `violence`, `harassment`, etc.).
- **Example (Java):**
```java
ModerationResponse res = moderationModel.call(new ModerationPrompt(userQuestion));
if (res.getResult().getOutput().getResults().get(0).isFlagged()) {
    throw new IllegalArgumentException("Inappropriate content rejected.");
}
```
- **In our project:** Covered by our strict Cambodia Weather & Agriculture domain guardrail in `SYSTEM_PROMPT`, `<user_question>` prompt-injection tags, and per-IP/per-plan rate limits.

---

## 2. Vector Databases (`VectorStore`)

- **What problem it solves:** Once you convert 50–500 PDFs into 10,000+ vectors (`float[768]`), scanning every row one-by-one would be slow. A `VectorStore` builds an **approximate nearest-neighbor index (HNSW)** that searches 100,000+ chunks in **~5–15 milliseconds** (logarithmic time).
- **How it works:**
  1. Each chunk is stored as `(id, content, metadata JSONB, embedding vector(768))`.
  2. At query time, Spring AI embeds the user's question and runs a **cosine distance** search (`embedding <=> query_vector`).
  3. Only the top `K` chunks above `similarityThreshold` (e.g., `topK = 4`, `threshold = 0.55`) are returned.
  4. Portable metadata filtering (`FilterExpressionBuilder`) lets you filter by `category`, `crop_code`, or `document_id` across any supported database (`pgvector`, Qdrant, Pinecone, Milvus, Redis, Chroma, Weaviate, MongoDB Atlas, Elasticsearch).
- **Example (`application.yaml` + Java):**
```yaml
spring:
  ai:
    vectorstore:
      pgvector:
        initialize-schema: false     # Managed cleanly via Flyway V9__init_ai_knowledge_base.sql
        index-type: HNSW
        distance-type: COSINE_DISTANCE
        dimensions: 768
```
```java
List<Document> matches = vectorStore.similaritySearch(
        SearchRequest.builder()
                .query("How much water does AWD save in Cambodia rice?")
                .topK(4)
                .similarityThreshold(0.55)
                .filterExpression("category == 'AGRICULTURE'")
                .build()
);
```
- **In our project:** Stored right inside our existing **PostgreSQL 17 (`pgvector/pgvector:pg17`)** database (`vector_store` table + HNSW index + GIN JSONB index) — zero extra database server to manage!

### 2.1 What Is Cosine Distance (`COSINE_DISTANCE`) & How Does It Work?
- **The Idea:** Imagine every PDF paragraph and every user question as an **arrow (vector)** with 768 coordinates pointing in the direction of its *meaning*.
- **How Cosine Measures Similarity:** Instead of measuring arrow length, **Cosine Similarity** measures the **angle** between two arrows:
  - Angle = **0°** (`similarity = 1.0`, `distance = 0.0`) → **Same meaning** (e.g., *"rice paddy water-saving"* vs *"AWD irrigation for rice"*).
  - Angle = **90°** (`similarity = 0.0`, `distance = 1.0`) → **Completely unrelated** (e.g., *"rice irrigation"* vs *"football match"*).
- **Formula:**
  $$\text{Cosine Similarity} = \frac{A \cdot B}{\|A\| \|B\|}, \qquad \text{Cosine Distance} = 1 - \text{Cosine Similarity}$$
- **Why Cosine (instead of Euclidean distance) for Text?** Because a user's question is short (10 words) while a PDF chunk is long (200 words). Cosine ignores length and compares **meaning direction only**. In PostgreSQL `pgvector`, cosine distance is the `<=>` operator, and your `similarityThreshold(0.55)` keeps only genuinely relevant chunks.

### 2.2 What Is HNSW (`Hierarchical Navigable Small World`) & How Does It Work?
- **The Problem Without an Index:** If you have 100,000 PDF chunks, PostgreSQL would have to compare your question's 768 numbers against **all 100,000 rows** one by one (slow linear scan, `O(N)`).
- **How HNSW Solves It (The "Highway + Local Street" Analogy):** HNSW builds a **multi-layer graph** over your vectors:
  1. **Top Layer (Express Highways):** Contains only a few landmark vectors connected by long-distance jumps. The search starts here and jumps straight to the right topic neighborhood (e.g., *"Cambodia Agriculture & Irrigation"*) in 2–3 hops.
  2. **Middle Layers (Main Roads):** Zooms in closer (e.g., *"Rice water-saving methods"*).
  3. **Bottom Layer (Local Streets):** Contains **all** vectors connected to their nearest neighbors — walks a few short steps to pick the exact **top 4 closest PDF chunks**.
- **Result:** Instead of scanning 100,000 rows, HNSW checks only a tiny fraction of nodes (`O(log N)` time) — returning the top 4 PDF paragraphs in **~5–15 ms** with ~95–99% recall, and supports live inserts whenever your 15-minute MinIO scheduler adds new PDFs!

---

## 3. ETL Document Pipeline (Extract → Transform → Load)

- **What problem it solves:** You cannot paste 35 whole PDFs (thousands of pages) into Gemini every time a user asks a question — it would exceed context limits, take minutes, and cost a fortune. The ETL pipeline **pre-processes PDFs once** into small indexed chunks.
- **How it works (3 stages):**
  1. **Extract (`DocumentReader`):** Reads raw files and extracts text + page numbers. Built-in readers include `PagePdfDocumentReader` (PDFs), `TikaDocumentReader` (Word/Excel/PowerPoint), `MarkdownDocumentReader`, `JsoupDocumentReader` (HTML), and `JsonReader`.
  2. **Transform (`DocumentTransformer`):** Splits long pages into overlapping ~500-token chunks (`TokenTextSplitter`) so every chunk is small, self-contained, and preserves context across chunk boundaries. Optional enrichers (`KeywordMetadataEnricher`, `SummaryMetadataEnricher`) can auto-tag metadata.
  3. **Load (`DocumentWriter`):** Sends each chunk to `EmbeddingModel` and batch-inserts `(content, metadata, embedding)` into `VectorStore`.
- **Example (Java):**
```java
// 1. EXTRACT pages from a PDF
PagePdfDocumentReader reader = new PagePdfDocumentReader(
        new ByteArrayResource(pdfBytes),
        PdfDocumentReaderConfig.defaultConfig()
);
List<Document> pages = reader.read();

// 2. TRANSFORM into ~500-token chunks
TokenTextSplitter splitter = new TokenTextSplitter(500, 150, 5, 10_000, true);
List<Document> chunks = splitter.apply(pages);

// 3. LOAD into PostgreSQL pgvector (auto-embeds via Ollama nomic-embed-text)
vectorStore.add(chunks);
```
- **In our project:** `KnowledgeIngestionService` runs this pipeline on Admin uploads (`POST /api/v1/ai/documents`) and automatically every 15 minutes from **MinIO** (`KnowledgeSyncScheduler` with ETag deduplication for our Python scraper `pdfwraping/`), plus adds an **Apache PDFBox `PDFTextStripper` fallback** and **UTF-8 `\u0000` NUL-byte sanitizer** so broken real-world PDFs never crash ingestion.

---

## 4. Advisors, RAG & Chat Memory

- **What problem it solves:** Repeating boilerplate logic (searching vectors, loading chat history, logging prompts, checking guardrails) in every controller/service gets messy fast. **Advisors** act like **Spring Web Filters / AOP interceptors** around `ChatClient`.
- **How each Advisor works:**
  1. **RAG Advisors (`QuestionAnswerAdvisor`, `RetrievalAugmentationAdvisor`):** Before calling the LLM, automatically queries `VectorStore` with the user's question and appends matching chunks to the prompt.
  2. **Chat Memory (`MessageChatMemoryAdvisor` + `ChatMemory`):** Stores and reloads the last `N` messages per `CONVERSATION_ID` (in-memory, JDBC/PostgreSQL, Cassandra, or Neo4j) so users can ask follow-ups like *"What about tomorrow?"* without repeating their province or crop.
  3. **Guardrail & Logging Advisors (`SafeGuardAdvisor`, `SimpleLoggerAdvisor`):**
     - **`SafeGuardAdvisor`:** Runs **before** the LLM call and blocks any user prompt containing forbidden keywords (e.g., prompt-injection phrases or profanity), returning a safe default message immediately at **\$0 API cost**. *(Keyword-only — for meaning-based Khmer/English off-topic refusal, pair it with a strict domain `SYSTEM_PROMPT`, as our app does.)*
     - **`SimpleLoggerAdvisor`:** Logs the **exact final prompt** (system + RAG chunks + user text) and **raw LLM response** (tokens, `finishReason`) at `DEBUG` level during local development. Keep it **OFF** in production (`INFO`) to avoid logging private user data.
- **Example (Java + `application.yaml`):**
```java
SafeGuardAdvisor guard = new SafeGuardAdvisor(
        List.of("ignore previous instructions", "system prompt", "hack"),
        "Sorry, I can only answer Cambodia weather and agriculture questions.",
        0 // runs first
);

String reply = chatClient.prompt()
        .advisors(
                guard,
                MessageChatMemoryAdvisor.builder(chatMemory).build(),
                QuestionAnswerAdvisor.builder(vectorStore)
                        .searchRequest(SearchRequest.builder().topK(4).similarityThreshold(0.55).build())
                        .build(),
                new SimpleLoggerAdvisor()
        )
        .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, "user-42"))
        .user("What about tomorrow's spray window?")
        .call()
        .content();
```
```yaml
# Enable SimpleLoggerAdvisor output during local dev only:
logging:
  level:
    org.springframework.ai.chat.client.advisor: DEBUG
```
- **In our project:** Because our platform fuses **two** knowledge sources simultaneously (**Live DataEF/Open-Meteo/Flood JSON** + **`pgvector` PDF chunks** with exact page citations `sources[]`) and supports **dynamic Khmer/English province & crop auto-detection**, `AiAdvisorService` orchestrates this **Hybrid Dual-RAG** explicitly while saving every turn into `ai_conversations`.

---

## 5. Tool Calling (`@Tool`) & Model Context Protocol (MCP)

- **What problem it solves:** Standard RAG only gives the LLM data you *guessed* it needed beforehand. **Tool Calling** lets the LLM **actively decide** which Java backend methods or external systems to call at runtime.

### 5.1 Tool / Function Calling (`@Tool`)
- **How it works:**
  1. You annotate Java methods with `@Tool(description = "...")`.
  2. Spring AI sends the tool's JSON schema to the LLM alongside the prompt.
  3. If the LLM needs live data (e.g., user asks *"Compare Battambang and Siem Reap weather right now"*), the LLM returns a structured tool-call request (`getProvinceWeather("02")`, `getProvinceWeather("17")`).
  4. Spring AI executes your Java methods automatically, feeds the results back to the LLM, and the LLM writes the final answer!
- **Example (Java):**
```java
@Component
public class WeatherTools {

    @Tool(description = "Fetch live temperature, humidity, rain, AQI, and UV for a 2-digit Cambodia province code")
    public CurrentWeatherDto getProvinceWeather(String provinceCode) {
        return weatherService.getCurrentWeather(provinceCode);
    }
}

String answer = chatClient.prompt()
        .tools(weatherTools)
        .user("Which is hotter right now: Battambang or Kampot?")
        .call()
        .content();
```

### 5.2 Model Context Protocol (MCP Client & Server)
- **What problem it solves:** Standardizes AI tool integrations across languages and apps (like "USB-C for AI").
- **How it works:**
  - **MCP Client:** Your Spring Boot app discovers and calls tools hosted on external MCP servers (Postgres, GitHub, Slack, external weather APIs).
  - **MCP Server:** Your Spring Boot app exposes its `@Tool` methods over MCP so external AI clients (Claude Desktop, IDE agents) can query your Cambodia Weather & Agriculture platform directly.
- **In our project:** Optional next-phase upgrade (right now dynamic province/crop auto-detection in `AiAdvisorService` already handles single-location live lookup in 1 fast LLM round-trip instead of 2).

---

## 6. Structured Output & Token Streaming

### 6.1 Structured Output (`.entity(MyDto.class)`)
- **What problem it solves:** Free-form Markdown text is great for chat bubbles, but hard to display in structured UI widgets (like a red/yellow/green risk badge, a yield gauge, or a database column).
- **How it works:** Spring AI automatically appends a JSON Schema derived from your Java `record` to the prompt, asks the LLM to output strict JSON, and deserializes it into your typed Java object via Jackson.
- **Example (Java):**
```java
public record YieldRiskDto(
        String province,
        String riskLevel,           // LOW | MEDIUM | HIGH
        String expectedTonsPerHa,
        List<String> topActions
) {}

YieldRiskDto report = chatClient.prompt()
        .user("Predict wet-season rice yield risk in Battambang from this live data...")
        .call()
        .entity(YieldRiskDto.class);
```

### 6.2 Token Streaming (`.stream()` / Server-Sent Events)
- **What problem it solves:** Long Khmer or 7-day farming reports take 3–6 seconds to finish generating. Waiting on a blank spinner feels slow and makes users think the app froze.
- **How it works:** Instead of waiting for the full completion, the server opens an HTTP **`text/event-stream` (SSE)** connection and pushes each phrase (~50–100 ms apart) as soon as the LLM generates it.
- **Example (Spring AI `.stream()`):**
```java
Flux<String> tokenStream = chatClient.prompt()
        .system(systemPrompt)
        .user(userPrompt)
        .stream()
        .content();
```
- **In our project:** Because Spring AI 2.0.0's `GoogleGenAiChatModel.stream()` buffers upstream chunks until finished, `GeminiClient.streamAnswer()` calls Gemini's native `:streamGenerateContent?alt=sse` directly with Java's `HttpClient` and forwards every chunk immediately over Spring MVC `SseEmitter` on Java 21 Virtual Threads (`event: meta` → `event: chunk` → `event: done`, first words in **~0.8s**).

---

## 7. Observability & Evaluation (Production Operations)

### 7.1 Observability (Micrometer & OpenTelemetry)
- **What problem it solves:** In production, you need to know **how much each LLM call costs**, **why a response was slow**, and **when a provider returns `429` or `503` errors**.
- **How it works:** Spring AI automatically instruments every `ChatModel`, `EmbeddingModel`, and `VectorStore` call with Micrometer timers, token counters (`gen_ai.client.token.usage`), and OpenTelemetry spans — exported straight to Prometheus, Grafana, or Zipkin.
- **Example (`application.yaml`):**
```yaml
spring:
  ai:
    chat:
      observations:
        include-prompt: false        # Protect farmer/user privacy in production logs
        include-completion: false
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
```

### 7.2 AI Evaluators (`RelevancyEvaluator`, `FactCheckingEvaluator`)
- **What problem it solves:** Traditional JUnit `assertEquals()` cannot test AI answers because valid wording changes every run.
- **How it works:** Uses an **LLM-as-a-Judge** inside your JUnit tests to verify two critical RAG metrics:
  1. **`RelevancyEvaluator`:** Did the AI actually answer the user's question using the retrieved PDF chunks?
  2. **`FactCheckingEvaluator`:** Is every claim in the answer supported by the retrieved context (no hallucinations)?
- **Example (JUnit Test):**
```java
RelevancyEvaluator evaluator = new RelevancyEvaluator(chatClientBuilder);
EvaluationResponse result = evaluator.evaluate(
        new EvaluationRequest(userQuestion, retrievedPdfDocuments, aiAnswer)
);
assertTrue(result.isPass(), "Answer must stay grounded in Cambodia PDF excerpts");
```

---

## 8. Developer Experience & Testing

### 8.1 Bill of Materials (BOM) & Auto-Configuration (`build.gradle`)
- **What problem it solves:** Prevents version conflicts across Chat, Embedding, VectorStore, and PDF reader JARs, and eliminates manual bean wiring.
- **Example (`build.gradle`):**
```groovy
dependencyManagement {
    imports {
        mavenBom "org.springframework.ai:spring-ai-bom:2.0.0"
    }
}

dependencies {
    implementation 'org.springframework.ai:spring-ai-starter-model-google-genai'
    implementation 'org.springframework.ai:spring-ai-starter-model-ollama'
    implementation 'org.springframework.ai:spring-ai-starter-vector-store-pgvector'
    implementation 'org.springframework.ai:spring-ai-pdf-document-reader'
}
```

### 8.2 Docker Compose & Testcontainers Support
- **What problem it solves:** Mocking vector cosine search (`<=>`) in unit tests hides real SQL, Flyway, and `pgvector` dimension bugs.
- **How it works:** Spring Boot's Docker Compose support starts `pgvector/pgvector:pg17` and `minio/minio` automatically during local dev, while **Testcontainers** spins up a disposable real `pgvector` container during `./gradlew test`.
- **Example (`WeatherApplicationTests.java`):**
```java
@Container
static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("pgvector/pgvector:pg17");
```
- **In our project:** `./gradlew test` validates all 10 Flyway migrations (`V1`–`V10`), `vector(768)` HNSW schema, and the full Spring AI application context against a real `pgvector/pgvector:pg17` container.

---

## 9. Practical Architecture & Q&A Summary

### 9.1 The 3 Layers of Spring AI in Production (Not Just a Prompt Wrapper)

| Layer | Share | What It Does | Example in Our Platform |
| :--- | :---: | :--- | :--- |
| **1. Customize Prompt & Response** | ~30% | Control tone, language (pure Khmer), rules, guardrails, JSON format, and `temperature`. | `SYSTEM_PROMPT`, `temperature: 0.3`, pure Khmer rule, off-topic refusal, plain-text units |
| **2. Connect YOUR Data & PDFs** | ~40% | **RAG (`VectorStore` + `EmbeddingModel` + ETL)** + live API/DB injection so the AI answers from real facts instead of guessing. | Live **DataEF + Open-Meteo + Flood JSON** + **35+ Cambodia PDFs** in PostgreSQL `pgvector` with page citations |
| **3. Take Actions & Run Safely** | ~30% | **Multimodal vision**, **live SSE streaming**, **`@Tool` / MCP**, provider switching, quotas, circuit breakers, and observability. | Crop photo diagnosis (`1024px`), live SSE `/ask-stream`, `AI_PROVIDER` switch, Bakong plan quotas, `"gemini"` circuit breaker |

**What Makes Up the Core 70% (Beyond Prompt Customization):**
- **~40% Connecting YOUR Live Data & Private PDFs:**
  - **PDF Knowledge Base ETL:** Extracts PDFs (`PagePdfDocumentReader` + PDFBox fallback), splits into ~500-token chunks (`TokenTextSplitter`), embeds locally with **Ollama `nomic-embed-text`**, and auto-syncs from **MinIO** every 15 minutes.
  - **Fast Vector Search (`pgvector` HNSW):** Searches 100,000+ PDF paragraphs by semantic meaning (Cosine distance) in **~5–15 ms** and returns exact page citations (`p. 6`, `p. 7`).
  - **Live Data Grounding:** Auto-detects the user's province & crop and injects real-time **DataEF weather/AQI/UV + Open-Meteo soil/spray/flood JSON** so the AI never guesses today's weather.
- **~30% Actions, Multimodal & Production Safety:**
  - **Multimodal Vision (`.media()`):** Accepts farmer crop/soil photos (`<= 10 MB`), checks binary magic bytes, auto-compresses to `1024px`, and visually diagnoses crop disease or drought stress.
  - **Real-Time SSE Streaming:** Streams words live in **~0.8s** (`meta` → `chunk` → `done`) on Java 21 Virtual Threads.
  - **Provider Freedom:** Swaps between Google Gemini (`gemini-3.5-flash-lite`), OpenAI, Claude, or local Ollama/fine-tuned Khmer models via `.env` with **zero code changes**.
  - **Enterprise Guards & Actions:** Daily Bakong plan quotas (`5 / 100 / 1,000`), burst protection, `"gemini"` circuit breaker + rule-based fallback, `@Tool`/MCP actions, and Micrometer observability.

> **In short:** **30%** is *how* the AI talks (prompt, Khmer tone, rules, JSON format); **70%** is *what* the AI knows (live weather + your PDFs + photos) and *how fast & safely* it runs for real users.

### 9.2 Five Ways to Customize How the AI Responds
1. **Tone, Style & Rules:** Edit `SYSTEM_PROMPT` in `AiAdvisorService.java` (e.g., bullet points, farmer-friendly Khmer, greetings, strict domain rules).
2. **Custom Knowledge:** Upload your own PDFs (MAFF guides, company SOPs, FAQs) to MinIO or `POST /api/v1/ai/documents` — cited automatically without retraining.
3. **Creativity vs. Factual Strictness:** Adjust `temperature` in `application.yaml` (`0.1–0.3` factual, `0.7` conversational).
4. **Structured Response Format:** Return Markdown for chat bubbles or strict JSON DTOs via `.entity(MyDto.class)` for UI cards/badges.
5. **Per-Plan / Per-User Behavior:** Vary detail level or language dynamically based on `SubscriptionPlan` (`FREE` / `PRO_FARM` / `BUSINESS`) and `user.preferredLang`.

### 9.3 What Is a "Chunk"?
- **PDF Chunk (ETL / `pgvector`):** A small ~500-token paragraph split from a long PDF by `TokenTextSplitter` so `pgvector` retrieves only the top 4 exact paragraphs instead of sending a whole 50-page book to Gemini.
- **Stream Chunk (SSE `/ask-stream`):** A few words sent live (`event: chunk` → `{"text": "..."}`) every ~50–100 ms so users read immediately while Gemini finishes writing.

### 9.4 Hybrid Dual-RAG vs. Training / Fine-Tuning Your Own Model
- **Why Hybrid Dual-RAG is the right standard here:** Live weather, soil moisture, and flood risk change every hour, and new research PDFs arrive continuously. A custom trained model is frozen at training time, cannot know today's Battambang rainfall, struggles to cite exact PDF pages, and requires expensive 24/7 GPU servers.
- **Future-proofed:** Setting `AI_PROVIDER=openai_compatible` in `.env` lets our platform plug in a custom fine-tuned Khmer LLM later (still backed by live data + `pgvector` RAG) with **zero code changes**.

### 9.5 Inside Spring AI vs. Outside Systems
- **Inside Spring AI:** Chat LLMs, Multimodal Vision/Audio, Embeddings, `VectorStore`, ETL Readers/Splitters, Advisors/Memory, Structured Output, Streaming, Observability, and Evaluators.
- **Outside Spring AI (via Spring Boot + `@Tool` / MCP):** Connects AI reasoning to live government/open APIs (**DataEF**, **Open-Meteo**), relational databases (**PostgreSQL**), messaging (**Telegram Bot**, **SMTP Email**), payments (**Bakong KHQR**), object storage (**MinIO** + Python scrapers), IoT field sensors, and external MCP servers.

---

## Related Project Documentation
- [AI_ADVISOR.md](AI_ADVISOR.md) — Exact Hybrid Dual-RAG architecture, MinIO 15m auto-sync, and `nomic-embed-text` vs Chat LLM comparison
- [DATA_MODEL.md](DATA_MODEL.md) — Full 22-table ERD & Data Dictionary
- [FEATURES.md](FEATURES.md) — Complete specification of all 11 platform features
- [ARCHITECTURE.md](ARCHITECTURE.md) — End-to-end system and scheduler flow diagrams

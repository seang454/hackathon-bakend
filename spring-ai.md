# Spring AI 2.0 Ecosystem — Complete Reference & Code Examples

Comprehensive, precise guide to the **Spring AI 2.0** ecosystem — what each component does, concise Java / YAML examples, and how it maps to the **Cambodia Weather & Agriculture Platform** (`rupp.co.weather`).

---

## What Is Spring AI?

**Spring AI** is the official Spring Framework project for building AI-enabled Java / Spring Boot applications.

Just as **Spring Data** gives you one portable API across relational and NoSQL databases, **Spring AI** gives you one portable Java API across:
- **LLMs & AI Models** (Google Gemini, OpenAI, Anthropic Claude, Ollama, AWS Bedrock, Azure OpenAI, Mistral, DeepSeek)
- **Vector Databases** (PostgreSQL `pgvector`, Qdrant, Pinecone, Milvus, Redis, Chroma, Weaviate, MongoDB Atlas, Elasticsearch)

You configure providers in `application.yaml` via Spring Boot starters — and swap models or vector stores without rewriting business logic.

---

## Ecosystem Map (At a Glance)

| # | Pillar | Core Spring AI APIs | Used in This Project? |
| :---: | :--- | :--- | :---: |
| **1** | **AI Model Integrations** | `ChatClient`, `ChatModel`, `EmbeddingModel`, `ImageModel`, Audio, Moderation, `.media()` | ✅ Chat, Multimodal Vision, Local Embeddings |
| **2** | **Vector Databases** | `VectorStore`, `PgVectorStore`, `SearchRequest`, `FilterExpressionBuilder` | ✅ `PgVectorStore` (`vector(768)`, HNSW cosine) |
| **3** | **ETL Document Pipeline** | `DocumentReader`, `PagePdfDocumentReader`, `TokenTextSplitter`, `DocumentWriter` | ✅ PDF → Chunks → `PgVectorStore` (+ PDFBox fallback) |
| **4** | **Advisors & RAG / Memory** | `QuestionAnswerAdvisor`, `RetrievalAugmentationAdvisor`, `ChatMemory`, `SafeGuardAdvisor` | ⚡ Custom Hybrid Dual-RAG (Live Open Data + `pgvector` PDFs) |
| **5** | **Tool Calling & MCP** | `@Tool`, `ToolCallback`, Spring AI MCP Client / Server | ⬜ Optional future enhancement |
| **6** | **Structured Output & Streaming** | `.entity(MyDto.class)`, `.stream()` (`Flux<String>`) | ⚡ Direct Gemini SSE (`/ask-stream`) for zero-buffer streaming |
| **7** | **Observability & Evaluation** | Micrometer (`spring.ai.*`), OpenTelemetry, `RelevancyEvaluator`, `FactCheckingEvaluator` | ⬜ Optional production upgrade |
| **8** | **Developer Experience & Testing** | Spring Boot Starters, `spring-ai-bom`, Docker Compose, Testcontainers | ✅ `spring-ai-bom:2.0.0`, `compose.yaml`, `pgvector/pgvector:pg17` Testcontainer |

---

## 1. AI Model Integrations (The "Brains")

### 1.1 Chat Models (`ChatClient` / `ChatModel`)
**Used for:** Sending system + user prompts to LLMs (Gemini, OpenAI, Claude, Ollama, etc.) and receiving text replies.

**Example (Java — `ChatClient`):**
```java
ChatClient chatClient = chatClientBuilder.build();

String answer = chatClient.prompt()
        .system("You are a Cambodia Weather & Agriculture advisor.")
        .user("Should I irrigate wet-season rice in Battambang today?")
        .call()
        .content();
```
> **Note for Gemini multi-part replies:** In Spring AI 2.0.0, `GoogleGenAiChatModel` may return multiple `Generation` parts inside `ChatResponse.getResults()`. Reading `.chatResponse()` and joining all non-thought `Generation` parts prevents mid-sentence truncation (see `GeminiClient.extractFullText()`).

---

### 1.2 Multimodal API (`.media()`)
**Used for:** Sending **images, PDFs, or audio** alongside text prompts to natively multimodal models (like `gemini-3.5-flash-lite` or GPT-4o).

**Example (Java — Crop Photo Diagnosis):**
```java
ChatResponse response = chatClient.prompt()
        .system(systemPrompt)
        .user(u -> u.text("Identify any crop disease or drought stress in this photo.")
                .media(MimeTypeUtils.IMAGE_JPEG, new ByteArrayResource(imageBytes)))
        .call()
        .chatResponse();
```
> **In this project:** `POST /api/v1/ai/ask` and `/ask-stream` accept optional `JPEG/PNG/WebP` photos (`<= 10 MB`), auto-compress them to `1024px` JPEG in memory, and send them alongside live weather + PDF excerpts.

---

### 1.3 Embedding Models (`EmbeddingModel`)
**Used for:** Converting text (PDF paragraphs or user questions) into **dense numerical vectors** (e.g., `float[768]`) so databases can match text by **semantic meaning** instead of exact keywords.

**Example (`application.yaml` — Hybrid Cloud Chat + Local Ollama Embeddings):**
```yaml
spring:
  ai:
    model:
      chat: google-genai
      embedding: ollama
    ollama:
      base-url: http://localhost:11434
      embedding:
        options:
          model: nomic-embed-text   # 274 MB, 768 dims, $0 cost, zero rate limits
```

**Example (Java):**
```java
float[] vector = embeddingModel.embed("Water-saving AWD irrigation for Cambodia rice");
// vector.length == 768
```
> **In this project:** `nomic-embed-text` embeds unlimited Cambodia research PDFs locally at \$0 cost (~15 ms/query).

---

### 1.4 Image Generation Models (`ImageModel`)
**Used for:** Generating new images from text descriptions (DALL-E 3, Stability AI, Imagen).

**Example (Java):**
```java
ImageResponse response = imageModel.call(
        new ImagePrompt("Infographic showing Alternate Wetting and Drying rice irrigation")
);
String imageUrl = response.getResult().getOutput().getUrl();
```

---

### 1.5 Audio Models (Speech-to-Text & Text-to-Speech)
**Used for:** Transcribing farmer voice notes (`AudioTranscriptionModel`, e.g., OpenAI Whisper) or reading weather alerts aloud (`SpeechModel` / TTS).

**Example (Java — Voice-to-Text):**
```java
String transcript = transcriptionModel.call(new FileSystemResource("farmer-voice-note.mp3"));
```

---

### 1.6 Moderation Models (`ModerationModel`)
**Used for:** Checking user input or model output for unsafe, hateful, or policy-violating content before processing.

**Example (Java):**
```java
ModerationResponse result = moderationModel.call(new ModerationPrompt(userInput));
boolean flagged = result.getResult().getOutput().getResults().get(0).isFlagged();
```

---

## 2. Vector Databases (`VectorStore`)

**Used for:** Storing text chunks + metadata + embedding vectors, and running fast **nearest-neighbor similarity search** (cosine / HNSW).

Supported backends include **PostgreSQL `pgvector`**, Qdrant, Pinecone, Milvus, Redis, Chroma, Weaviate, MongoDB Atlas, Elasticsearch, Neo4j, and Oracle.

**Example (`application.yaml` — `PgVectorStore`):**
```yaml
spring:
  ai:
    vectorstore:
      pgvector:
        initialize-schema: false     # Managed cleanly via Flyway V9
        index-type: HNSW
        distance-type: COSINE_DISTANCE
        dimensions: 768
```

**Example (Java — Semantic Search + Metadata Filter):**
```java
List<Document> matches = vectorStore.similaritySearch(
        SearchRequest.builder()
                .query("How much water does AWD save in Battambang rice?")
                .topK(4)
                .similarityThreshold(0.55)
                .filterExpression("category == 'AGRICULTURE'")
                .build()
);
```
> **In this project:** PostgreSQL `pgvector` HNSW searches thousands of Cambodia PDF chunks in **~5–15 ms** (`KnowledgeIngestionService.searchRelevantChunks()`).

---

## 3. ETL Document Pipeline (Extract → Transform → Load)

**Used for:** Ingesting unstructured files (PDF, Word, HTML, Markdown, JSON) into your `VectorStore`.

| Stage | Spring AI Interface | Built-in Implementations |
| :--- | :--- | :--- |
| **Extract** | `DocumentReader` | `PagePdfDocumentReader`, `ParagraphPdfDocumentReader`, `TikaDocumentReader` (DOCX/XLSX/PPTX), `MarkdownDocumentReader`, `JsoupDocumentReader`, `JsonReader` |
| **Transform** | `DocumentTransformer` | `TokenTextSplitter`, `KeywordMetadataEnricher`, `SummaryMetadataEnricher` |
| **Load** | `DocumentWriter` | Any `VectorStore` (`PgVectorStore`, `QdrantVectorStore`, etc.) |

**Example (Java — PDF → Chunks → `pgvector`):**
```java
// 1. Extract pages from PDF
PagePdfDocumentReader reader = new PagePdfDocumentReader(
        new ByteArrayResource(pdfBytes),
        PdfDocumentReaderConfig.defaultConfig()
);
List<Document> pages = reader.read();

// 2. Transform: split into overlapping token chunks
TokenTextSplitter splitter = new TokenTextSplitter(500, 150, 5, 10_000, true);
List<Document> chunks = splitter.apply(pages);

// 3. Load: embed with Ollama nomic-embed-text & save to PostgreSQL pgvector
vectorStore.add(chunks);
```
> **In this project:** `KnowledgeIngestionService` adds an automatic **Apache PDFBox `PDFTextStripper` fallback** (for malformed PDFs that cause `StackOverflowError` / `TimSort` errors) and a **UTF-8 `\u0000` NUL-byte sanitizer** for PostgreSQL safety, synced automatically from MinIO every 15 minutes.

---

## 4. Advisors & RAG / Chat Memory

**Used for:** Plug-in interceptors (like Spring Web filters) that automatically wrap every `ChatClient` call with RAG lookup, conversation history, logging, or safety guardrails.

### 4.1 RAG Advisor (`QuestionAnswerAdvisor` / `RetrievalAugmentationAdvisor`)
```java
String reply = chatClient.prompt()
        .advisors(QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder().topK(4).similarityThreshold(0.55).build())
                .build())
        .user("What were the 2011 Cambodia flood damages?")
        .call()
        .content();
```

### 4.2 Chat Memory (`MessageChatMemoryAdvisor`)
**Used for:** Remembering multi-turn conversation history per user/session (backed by In-Memory, JDBC/PostgreSQL, Cassandra, or Neo4j).

```java
String reply = chatClient.prompt()
        .advisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
        .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, "user-1-session"))
        .user("And what about tomorrow's spray window?")
        .call()
        .content();
```

### 4.3 Guardrails & Logging (`SafeGuardAdvisor`, `SimpleLoggerAdvisor`)
```java
chatClient.prompt()
        .advisors(
                new SafeGuardAdvisor(List.of("forbidden-topic")),
                new SimpleLoggerAdvisor()
        )
        .user(question)
        .call()
        .content();
```
> **In this project:** Instead of a single-source RAG advisor, `AiAdvisorService` implements **Hybrid Dual-RAG** so every prompt fuses **both** live DataEF/Open-Meteo/Flood JSON **and** `pgvector` PDF chunks with exact page citations (`sources[]`).

---

## 5. Tool Calling (`@Tool`) & Model Context Protocol (MCP)

### 5.1 Tool / Function Calling (`@Tool`)
**Used for:** Letting the LLM decide **on its own** to invoke your Java `@Service` methods (e.g., look up live weather for another province, query a database, or trigger a Telegram alert).

**Example (Java):**
```java
@Component
public class WeatherTools {

    @Tool(description = "Get live temperature, humidity, and rain for a Cambodian province code (e.g. '02' for Battambang)")
    public CurrentWeatherDto getProvinceWeather(String provinceCode) {
        return weatherService.getCurrentWeather(provinceCode);
    }
}

// Pass tool to ChatClient:
String reply = chatClient.prompt()
        .tools(weatherTools)
        .user("Compare live temperature between Battambang and Kampot right now.")
        .call()
        .content();
```

### 5.2 Model Context Protocol (MCP Client & Server)
**Used for:** Standardizing how AI apps connect to external tools and data sources across languages.
- **Spring AI MCP Client:** Lets your Spring Boot app call external MCP servers (GitHub, Postgres, Slack, Weather APIs).
- **Spring AI MCP Server:** Exposes your `@Tool` Java methods as an MCP server so external AI agents (Claude, IDE agents) can query your Cambodia Weather & Agriculture platform directly.

---

## 6. Structured Output & Streaming

### 6.1 Structured Output (`.entity(MyDto.class)`)
**Used for:** Forcing the LLM to reply in valid JSON matching a Java `record` / DTO schema and automatically deserializing it — ideal for UI cards, risk badges, or automated pipelines.

**Example (Java):**
```java
public record YieldRiskDto(
        String province,
        String riskLevel,       // LOW | MEDIUM | HIGH
        String yieldRangeTonsPerHa,
        List<String> actionSteps
) {}

YieldRiskDto forecast = chatClient.prompt()
        .user("Estimate wet-season rice yield risk in Battambang from this live weather JSON...")
        .call()
        .entity(YieldRiskDto.class);
```

### 6.2 Token Streaming (`.stream()` / SSE)
**Used for:** Delivering answers word-by-word in real time (ChatGPT-style typing UX) instead of making users wait for the entire response.

**Example (Spring AI Reactive `.stream()`):**
```java
Flux<String> tokens = chatClient.prompt()
        .system(systemPrompt)
        .user(userPrompt)
        .stream()
        .content();
```
> **In this project:** Spring AI 2.0.0's `GoogleGenAiChatModel.stream()` buffers upstream chunks until completion, so `GeminiClient.streamAnswer()` calls Gemini's native `:streamGenerateContent?alt=sse` directly with Java's `HttpClient` and emits `event: meta` → `event: chunk` → `event: done` over Spring MVC `SseEmitter` on Java 21 Virtual Threads (first token in ~0.8s).

---

## 7. Observability & Evaluation (Production Operations)

### 7.1 Micrometer & OpenTelemetry Observability
**Used for:** Tracking **latency**, **prompt/completion token counts**, **cost**, **vector search duration**, and **model errors** in Prometheus, Grafana, or Zipkin automatically.

**Example (`application.yaml`):**
```yaml
spring:
  ai:
    chat:
      observations:
        include-prompt: false        # Keep false in production to protect user privacy
        include-completion: false
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
```

### 7.2 Automated AI Evaluators (`RelevancyEvaluator`, `FactCheckingEvaluator`)
**Used for:** Automated JUnit quality tests that use an LLM-as-a-Judge to verify your RAG answers are **relevant** and **free of hallucinations**.

**Example (JUnit Test):**
```java
RelevancyEvaluator evaluator = new RelevancyEvaluator(chatClientBuilder);
EvaluationResponse result = evaluator.evaluate(
        new EvaluationRequest(userQuestion, retrievedPdfDocuments, aiAnswer)
);
assertTrue(result.isPass(), "AI answer should stay grounded in retrieved PDFs");
```

---

## 8. Developer Experience & Testing

### 8.1 Bill of Materials (BOM) & Starters (`build.gradle`)
**Used for:** Keeping all Spring AI modules version-aligned with zero dependency conflicts.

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

### 8.2 Docker Compose & Testcontainers Integration
**Used for:** Automatically running `pgvector/pgvector:pg17` (and optional Ollama/MinIO containers) during local development and automated `./gradlew test` runs without mocking the database.

**Example (`Testcontainers` in JUnit):**
```java
@Container
static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("pgvector/pgvector:pg17");
```
> **In this project:** `WeatherApplicationTests` runs Flyway `V1`–`V10` and boots the full Spring AI `PgVectorStore` context against a real `pgvector/pgvector:pg17` Testcontainer.

---

## Related Project Docs
- [AI_ADVISOR.md](AI_ADVISOR.md) — Exact Hybrid Dual-RAG architecture, MinIO auto-sync, and `nomic-embed-text` vs Chat LLM breakdown
- [DATA_MODEL.md](DATA_MODEL.md) — Full 22-table ERD & Data Dictionary (`vector_store`, `knowledge_documents`, `ai_conversations`)
- [FEATURES.md](FEATURES.md) — All 11 platform features and endpoints
- [TECH_STACK.md](TECH_STACK.md) — Full backend & infrastructure technology stack

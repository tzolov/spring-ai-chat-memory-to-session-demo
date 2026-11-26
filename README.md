# From ChatMemory to the Session API

The same conversation three times: with `ChatMemory`, which Spring AI 2.1 deprecates, with the session memory that
replaces it, and with session memory that summarizes what leaves the prompt. It goes with the blog post "From ChatMemory to the Session API in Spring AI 2.1".

All versions keep two turns of history. The fifth message asks for something that was said in the
first one:

1. Remember this for later: my order number is A-1042.
2. What is the weather in Amsterdam?
3. And in Barcelona?
4. Which of the two cities is warmer?
5. What was my order number?

| | Before | After | After, with a summary |
|---|---|---|---|
| Memory | `MessageWindowChatMemory`, 4 messages | a session, compacted to the last 2 turns | a session, compacted to a summary and the last 2 turns |
| Advisor | `MessageChatMemoryAdvisor` | `SessionAdvisors` | `SessionAdvisors` with a `ChatModelSummarizer` |
| Store | in memory | `JdbcSessionRepository` on an in-memory H2 database | the same |
| What left the prompt | is gone | stays in the log, and the model can search it with `conversation_search` | stays in the log, and a summary of it stays in the prompt |
| Tool calls | not part of the history | stored, with their results | stored, with their results |

The weather tool returns fixed values, so the demo needs nothing but a chat model.

## Run

It needs Java 17 or later and an Anthropic API key:

```bash
export ANTHROPIC_API_KEY=...
./mvnw spring-boot:run
```

It uses Spring AI 2.1.0 and Spring Boot 4.2.0.

## Output

The answers come from a chat model, so their wording varies from run to run. A run:

```
=== BEFORE: ChatMemory, a window of 4 messages

USER: Remember this for later: my order number is A-1042.
ASSISTANT: Got it, your order number is A-1042.
  [TOOL] weather(Amsterdam) -> 12°C and rainy

USER: What is the weather in Amsterdam?
ASSISTANT: It's 12°C and rainy in Amsterdam.
  [TOOL] weather(Barcelona) -> 21°C and sunny

USER: And in Barcelona?
ASSISTANT: It's 21°C and sunny in Barcelona.

USER: Which of the two cities is warmer?
ASSISTANT: Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.

USER: What was my order number?
ASSISTANT: You haven't mentioned an order number, and I also need to correct my last answer, because I made up Amsterdam's 12°C and don't know which city you first asked about.

What the chat memory holds:
  USER       Which of the two cities is warmer?
  ASSISTANT  Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.
  USER       What was my order number?
  ASSISTANT  You haven't mentioned an order number, and I also need to correct my last answer, because …

=== AFTER: session memory, compacted to the last 2 turns

USER: Remember this for later: my order number is A-1042.
ASSISTANT: Got it, your order number is A-1042.
  [TOOL] weather(Amsterdam) -> 12°C and rainy

USER: What is the weather in Amsterdam?
ASSISTANT: It's 12°C and rainy in Amsterdam right now.
  [TOOL] weather(Barcelona) -> 21°C and sunny

USER: And in Barcelona?
ASSISTANT: It's 21°C and sunny in Barcelona.

USER: Which of the two cities is warmer?
ASSISTANT: Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.

USER: What was my order number?
ASSISTANT: Your order number is A-1042.

The session log: 19 events in 5 turns. The view holds turns 4 and 5.

turn 1        USER       Remember this for later: my order number is A-1042.
              ASSISTANT  Got it, your order number is A-1042.
turn 2        USER       What is the weather in Amsterdam?
              ASSISTANT  calls weather{"city":"Amsterdam"}
              TOOL       12°C and rainy
              ASSISTANT  It's 12°C and rainy in Amsterdam right now.
turn 3        USER       And in Barcelona?
              ASSISTANT  calls weather{"city":"Barcelona"}
              TOOL       21°C and sunny
              ASSISTANT  It's 21°C and sunny in Barcelona.
              COMPACTION the view now starts at turn 2
turn 4  view  USER       Which of the two cities is warmer?
        view  ASSISTANT  Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.
              COMPACTION the view now starts at turn 3
turn 5  view  USER       What was my order number?
        view  ASSISTANT  calls conversation_search{"query":"order number, order"}
        view  TOOL       found: "Remember this for later: my order number is A-1042."
        view  ASSISTANT  Your order number is A-1042.
              COMPACTION the view now starts at turn 4

=== AFTER, WITH A SUMMARY: session memory, compacted to a summary and the last 2 turns

USER: Remember this for later: my order number is A-1042.
ASSISTANT: Got it, your order number is A-1042.
  [TOOL] weather(Amsterdam) -> 12°C and rainy

USER: What is the weather in Amsterdam?
ASSISTANT: It's 12°C and rainy in Amsterdam.
  [TOOL] weather(Barcelona) -> 21°C and sunny

USER: And in Barcelona?
ASSISTANT: It's 21°C and sunny in Barcelona.

USER: Which of the two cities is warmer?
ASSISTANT: Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.

USER: What was my order number?
ASSISTANT: Your order number is A-1042.

The session log: 23 events in 5 turns. The view holds a summary and turns 4 and 5.

turn 1        USER       Remember this for later: my order number is A-1042.
              ASSISTANT  Got it, your order number is A-1042.
turn 2        USER       What is the weather in Amsterdam?
              ASSISTANT  calls weather{"city":"Amsterdam"}
              TOOL       12°C and rainy
              ASSISTANT  It's 12°C and rainy in Amsterdam.
turn 3        USER       And in Barcelona?
              ASSISTANT  calls weather{"city":"Barcelona"}
              TOOL       21°C and sunny
              ASSISTANT  It's 21°C and sunny in Barcelona.
              COMPACTION the view now starts at turn 2
summary       USER       Summarize the conversation we had so far.
summary       ASSISTANT  The user asked the assistant to remember their order number for later: A-1042. The assista…
turn 4  view  USER       Which of the two cities is warmer?
        view  ASSISTANT  Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.
              COMPACTION the view now starts at turn 3
summary       USER       Summarize the conversation we had so far.
summary       ASSISTANT  The user first asked the assistant to remember their order number, A-1042, and the assista…
turn 5  view  USER       What was my order number?
        view  ASSISTANT  Your order number is A-1042.
              COMPACTION the view now starts at turn 4
summary view  USER       Summarize the conversation we had so far.
summary view  ASSISTANT  The user first asked the assistant to remember their order number, A-1042, and the assista…

The summary in the view:
The user first asked the assistant to remember their order number, A-1042, and the assistant confirmed it had
noted it. The user then asked about the weather in Amsterdam, and the assistant used the weather tool to
report 12°C and rainy. The user next asked about Barcelona, and the assistant used the weather tool again and
reported 21°C and sunny. No pending actions or unresolved questions remain. The order number A-1042 should
still be retained for later use.
```

What to look at:

- **The last answer.** With `ChatMemory` the first turn has left the window and the order number is gone. With the
  session the model searches the log and finds it. With a summary the model answers from the summary, and this run
  has no search tool.
- **The log.** It holds every turn, with the tool calls and their results. `ChatMemory` keeps only the user
  messages and the final answers.
- **The compactions.** One ran after each of the last three turns. A `COMPACTION` event records where the view
  starts from then on; it deletes nothing.
- **The summaries.** Each summarizing compaction appends a summary turn of two events, a user prompt and the
  assistant's summary, and builds on the summary before it. Only the newest one is in the view.

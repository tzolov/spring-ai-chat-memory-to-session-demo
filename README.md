# From ChatMemory to the Session API

The same conversation twice: with `ChatMemory`, which Spring AI 2.1 deprecates, and with the session memory that
replaces it. It goes with the blog post "From ChatMemory to the Session API in Spring AI 2.1".

Both versions keep two turns of history. The fifth message asks for something that was said in the
first one:

1. Remember this for later: my order number is A-1042.
2. What is the weather in Amsterdam?
3. And in Barcelona?
4. Which of the two cities is warmer?
5. What was my order number?

| | Before | After |
|---|---|---|
| Memory | `MessageWindowChatMemory`, 4 messages | a session, compacted to the last 2 turns |
| Advisor | `MessageChatMemoryAdvisor` | `SessionAdvisors` |
| Store | in memory | `JdbcSessionRepository` on an in-memory H2 database |
| What left the prompt | is gone | stays in the log, and the model can search it with `conversation_search` |
| Tool calls | not part of the history | stored, with their results |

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
ASSISTANT: Barcelona is warmer.

USER: What was my order number?
ASSISTANT: You haven't mentioned an order number in this conversation.

What the chat memory holds:
  USER       Which of the two cities is warmer?
  ASSISTANT  Barcelona is warmer.
  USER       What was my order number?
  ASSISTANT  You haven't mentioned an order number in this conversation.

=== AFTER: session memory, compacted to the last 2 turns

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

The session log: 19 events in 5 turns. The view holds turns 4 and 5.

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
turn 4  view  USER       Which of the two cities is warmer?
        view  ASSISTANT  Barcelona is warmer, at 21°C compared with Amsterdam's 12°C.
              COMPACTION the view now starts at turn 3
turn 5  view  USER       What was my order number?
        view  ASSISTANT  calls conversation_search{"query":"order number, order"}
        view  TOOL       found: "Remember this for later: my order number is A-1042."
        view  ASSISTANT  Your order number is A-1042.
              COMPACTION the view now starts at turn 4
```

What to look at:

- **The last answer.** With `ChatMemory` the first turn has left the window and the order number is gone. With the
  session the model searches the log and finds it.
- **The log.** It holds every turn, with the tool calls and their results. `ChatMemory` keeps only the user
  messages and the final answers.
- **The compactions.** One ran after each of the last three turns. A `COMPACTION` event records where the view
  starts from then on; it deletes nothing.

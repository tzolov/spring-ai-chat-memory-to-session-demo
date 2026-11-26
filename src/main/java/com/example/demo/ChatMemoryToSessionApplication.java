package com.example.demo;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.CompactionBoundary;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.session.tool.SessionRecallTools;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * The same conversation twice: with the deprecated ChatMemory and with session memory. Both keep two turns of
 * history. The last question asks for something that was said in the first turn.
 */
@SpringBootApplication
public class ChatMemoryToSessionApplication {

	static final List<String> CONVERSATION = List.of(
			"Remember this for later: my order number is A-1042.",
			"What is the weather in Amsterdam?",
			"And in Barcelona?",
			"Which of the two cities is warmer?",
			"What was my order number?");

	static final String SYSTEM = "Answer in one short sentence. "
			+ "Do not repeat details from earlier in the conversation unless you are asked for them.";

	static final String RECALL = " Earlier parts of the conversation may no longer be in view: "
			+ "search the conversation before you say that you do not know something the user told you.";

	public static void main(String[] args) {
		SpringApplication.run(ChatMemoryToSessionApplication.class, args);
	}

	@Bean
	CommandLineRunner demo(ChatClient.Builder chatClientBuilder, SessionService sessionService, ChatModel chatModel) {
		return args -> {
			before(chatClientBuilder.clone());
			after(chatClientBuilder.clone(), sessionService);
			afterWithSummary(chatClientBuilder.clone(), sessionService, chatModel);
		};
	}

	/** Before: ChatMemory, deprecated in Spring AI 2.1 and removed in 3.0.0. */
	@SuppressWarnings("removal")
	void before(ChatClient.Builder chatClientBuilder) {
		System.out.println("=== BEFORE: ChatMemory, a window of 4 messages");

		ChatMemory chatMemory = MessageWindowChatMemory.builder().maxMessages(4).build();

		ChatClient chatClient = chatClientBuilder // @formatter:off
			.defaultSystem(SYSTEM)
			.defaultTools(new WeatherTools())
			.defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
			.build(); // @formatter:on

		String conversationId = UUID.randomUUID().toString();
		for (String text : CONVERSATION) {
			String answer = chatClient.prompt()
				.user(text)
				.advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, conversationId))
				.call()
				.content();
			print(text, answer);
		}

		System.out.println("\nWhat the chat memory holds:");
		chatMemory.get(conversationId).forEach(message -> System.out.println("  " + line(message)));
	}

	/** After: session memory, with a compaction that keeps two turns and a recall tool. */
	void after(ChatClient.Builder chatClientBuilder, SessionService sessionService) {
		System.out.println("\n=== AFTER: session memory, compacted to the last 2 turns");

		ChatClient chatClient = chatClientBuilder // @formatter:off
			.defaultSystem(SYSTEM + RECALL)
			.defaultTools(new WeatherTools(), SessionRecallTools.builder(sessionService).build())
			.defaultAdvisors(SessionAdvisors.builder(sessionService)
				// when more than 2 turns are in view, keep the last 2
				.compaction(new TurnCountTrigger(2), WindowCompactionStrategy.builder().lastTurns(2).build())
				// the recall tool reads the session id from the tool context
				.sessionIdInToolContext(true)
				.build())
			.build(); // @formatter:on

		String sessionId = UUID.randomUUID().toString();
		for (String text : CONVERSATION) {
			String answer = chatClient.prompt()
				.user(text)
				.advisors(SessionAdvisors.session(sessionId))
				.call()
				.content();
			print(text, answer);
		}

		printLog(sessionService, sessionId);
	}

	/** After, with a summary: what a compaction takes out of the view is summarized, and there is no recall tool. */
	void afterWithSummary(ChatClient.Builder chatClientBuilder, SessionService sessionService, ChatModel chatModel) {
		System.out.println("\n=== AFTER, WITH A SUMMARY: session memory, compacted to a summary and the last 2 turns");

		ChatClient chatClient = chatClientBuilder // @formatter:off
			.defaultSystem(SYSTEM)
			.defaultTools(new WeatherTools())
			.defaultAdvisors(SessionAdvisors.builder(sessionService)
				.compaction(new TurnCountTrigger(2),
					WindowCompactionStrategy.builder()
						.lastTurns(2)
						// a model call summarizes the turns that leave the view
						.summarizer(ChatModelSummarizer.builder(chatModel).build())
						.build())
				.build())
			.build(); // @formatter:on

		String sessionId = UUID.randomUUID().toString();
		for (String text : CONVERSATION) {
			String answer = chatClient.prompt()
				.user(text)
				.advisors(SessionAdvisors.session(sessionId))
				.call()
				.content();
			print(text, answer);
		}

		printLog(sessionService, sessionId);

		// the summary that is in the view: a synthetic assistant message
		sessionService.getEvents(sessionId, EventFilter.active())
			.stream()
			.filter(event -> event.isSynthetic() && event.getMessageType() == MessageType.ASSISTANT)
			.findFirst()
			.ifPresent(summary -> System.out.println("\nThe summary in the view:\n" + summary.getMessage().getText()));
	}

	/** Prints the whole log by turn, and marks the events that are in the view, the part sent to the model. */
	static void printLog(SessionService sessionService, String sessionId) {
		List<SessionEvent> log = sessionService.getEvents(sessionId);
		Set<String> view = sessionService.getEvents(sessionId, EventFilter.active())
			.stream()
			.map(SessionEvent::getId)
			.collect(Collectors.toSet());

		// a turn starts with a user message
		Map<String, Integer> turnOf = new HashMap<>();
		int turns = 0;
		for (SessionEvent event : log) {
			if (event.hasMessage() && !event.isSynthetic() && event.getMessageType() == MessageType.USER) {
				turns++;
			}
			turnOf.put(event.getId(), turns);
		}
		List<Integer> turnsInView = log.stream()
			.filter(event -> view.contains(event.getId()) && !event.isSynthetic())
			.map(event -> turnOf.get(event.getId()))
			.distinct()
			.toList();
		boolean summaryInView = log.stream().anyMatch(event -> view.contains(event.getId()) && event.isSynthetic());
		System.out.println("\nThe session log: " + log.size() + " events in " + turns + " turns. The view holds "
				+ (summaryInView ? "a summary and " : "") + "turns "
				+ turnsInView.stream().map(String::valueOf).collect(Collectors.joining(" and ")) + ".\n");

		int printedTurn = 0;
		for (SessionEvent event : log) {
			int turn = turnOf.get(event.getId());
			boolean firstOfTurn = event.hasMessage() && !event.isSynthetic() && turn != printedTurn;
			printedTurn = firstOfTurn ? turn : printedTurn;
			String content = event.hasMessage() ? line(event.getMessage()) : compaction(event, turnOf);
			String label = event.isSynthetic() ? "summary" : firstOfTurn ? "turn " + turn : "";
			System.out.println(String.format("%-8s%-6s%s", label, view.contains(event.getId()) ? "view" : "", content));
		}
	}

	/** A compaction event records which events it keeps: the view starts at the first of them. */
	static String compaction(SessionEvent event, Map<String, Integer> turnOf) {
		Object kept = event.getPayload().get(CompactionBoundary.PAYLOAD_PRESERVED);
		int firstTurn = ((Collection<?>) kept).stream().mapToInt(id -> turnOf.get(String.valueOf(id))).min().orElse(0);
		return String.format("%-10s the view now starts at turn %d", event.getType(), firstTurn);
	}

	static void print(String question, String answer) {
		System.out.println("\nUSER: " + question);
		System.out.println("ASSISTANT: " + shorten(answer, 300));
	}

	static String line(Message message) {
		String text = message.getText();
		if (message instanceof AssistantMessage assistant && assistant.hasToolCalls()) {
			text = "calls " + assistant.getToolCalls()
				.stream()
				.map(call -> call.name() + call.arguments())
				.collect(Collectors.joining(", "));
		}
		if (message instanceof ToolResponseMessage tool) {
			text = tool.getResponses().stream().map(response -> toolResult(response.responseData())).collect(Collectors.joining(", "));
		}
		return String.format("%-10s %s", message.getMessageType(), shorten(text, 90));
	}

	/** The result of a tool as plain text; for the recall tool, the text of the first message it found. */
	static String toolResult(String data) {
		Matcher found = Pattern.compile("\"text\":\"(.*?)\"[,}]").matcher(data);
		return found.find() ? "found: \"" + found.group(1) + "\"" : data.replaceAll("^\"|\"$", "");
	}

	static String shorten(String text, int max) {
		String oneLine = (text == null) ? "" : text.replaceAll("\\s+", " ").trim();
		return (oneLine.length() > max) ? oneLine.substring(0, max) + "…" : oneLine;
	}

	/** A weather tool with fixed answers, so the demo needs no other service. */
	static class WeatherTools {

		@Tool(description = "Get the current weather for a city")
		String weather(String city) {
			String weather = city.toLowerCase().contains("barcelona") ? "21°C and sunny" : "12°C and rainy";
			System.out.println("  [TOOL] weather(" + city + ") -> " + weather);
			return weather;
		}

	}

}

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageParam;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class Main {
    public static void main(String[] args) {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];

        String apiKey = System.getenv("OPENROUTER_API_KEY");
        String baseUrl = System.getenv("OPENROUTER_BASE_URL");
        if (baseUrl == null || baseUrl.isEmpty()) {
            baseUrl = "https://openrouter.ai/api/v1";
        }

        if (apiKey == null || apiKey.isEmpty()) {
            throw new RuntimeException("OPENROUTER_API_KEY is not set");
        }

        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .build();

        ChatCompletionTool readTool = ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(
                        FunctionDefinition.builder()
                                .name("Read")
                                .description("Read and return the contents of a file")
                                .parameters(
                                        FunctionParameters.builder()
                                                .putAdditionalProperty("type", JsonValue.from("object"))
                                                .putAdditionalProperty("properties", JsonValue.from(
                                                        Map.of("file_path", Map.of(
                                                                "type", "string",
                                                                "description", "The path to the file to read"
                                                        ))
                                                ))
                                                .putAdditionalProperty("required", JsonValue.from(List.of("file_path")))
                                                .build()
                                )
                                .build()
                )
                .build();

        try {
            ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                    .model("anthropic/claude-haiku-4.5")
                    .addTool(readTool)
                    .addUserMessage(prompt);

            ObjectMapper mapper = new ObjectMapper();

            while (true) {
                ChatCompletion response = client.chat().completions().create(builder.build());

                if (response.choices().isEmpty()) {
                    throw new RuntimeException("no choices in response");
                }

                ChatCompletionMessage message = response.choices().get(0).message();

                // Record the assistant's turn in the conversation history
                builder.addMessage(message);

                List<ChatCompletionMessageToolCall> toolCalls = message.toolCalls().orElse(List.of());

                if (toolCalls.isEmpty()) {
                    // No more tool calls requested -> final answer, print and exit loop
                    System.out.print(message.content().orElse(""));
                    break;
                }

                for (ChatCompletionMessageToolCall toolCall : toolCalls) {
                    String functionName = toolCall.function().name();
                    String argumentsJson = toolCall.function().arguments();
                    String result;

                    try {
                        if ("Read".equalsIgnoreCase(functionName)) {
                            JsonNode argsNode = mapper.readTree(argumentsJson);
                            String filePath = argsNode.get("file_path").asText();
                            result = Files.readString(Path.of(filePath));
                        } else {
                            result = "Error: unknown tool " + functionName;
                        }
                    } catch (Exception e) {
                        result = "Error executing tool: " + e.getMessage();
                    }

                    System.err.println("Executed tool " + functionName + " -> " + result.length() + " chars");

                    builder.addMessage(ChatCompletionMessageParam.ofTool(
                            ChatCompletionToolMessageParam.builder()
                                    .toolCallId(toolCall.id())
                                    .content(result)
                                    .build()
                    ));
                }
            }

        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
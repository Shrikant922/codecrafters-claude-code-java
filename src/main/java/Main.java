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

import java.io.BufferedReader;
import java.io.InputStreamReader;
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

        ChatCompletionTool writeTool = ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(
                        FunctionDefinition.builder()
                                .name("Write")
                                .description("Write content to a file")
                                .parameters(
                                        FunctionParameters.builder()
                                                .putAdditionalProperty("type", JsonValue.from("object"))
                                                .putAdditionalProperty("properties", JsonValue.from(
                                                        Map.of(
                                                                "file_path", Map.of(
                                                                        "type", "string",
                                                                        "description", "The path of the file to write to"
                                                                ),
                                                                "content", Map.of(
                                                                        "type", "string",
                                                                        "description", "The content to write to the file"
                                                                )
                                                        )
                                                ))
                                                .putAdditionalProperty("required", JsonValue.from(List.of("file_path", "content")))
                                                .build()
                                )
                                .build()
                )
                .build();

        ChatCompletionTool bashTool = ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(
                        FunctionDefinition.builder()
                                .name("Bash")
                                .description("Execute a shell command")
                                .parameters(
                                        FunctionParameters.builder()
                                                .putAdditionalProperty("type", JsonValue.from("object"))
                                                .putAdditionalProperty("properties", JsonValue.from(
                                                        Map.of("command", Map.of(
                                                                "type", "string",
                                                                "description", "The command to execute"
                                                        ))
                                                ))
                                                .putAdditionalProperty("required", JsonValue.from(List.of("command")))
                                                .build()
                                )
                                .build()
                )
                .build();

        try {
            ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                    .model("anthropic/claude-haiku-4.5")
                    .addTool(readTool)
                    .addTool(writeTool)
                    .addTool(bashTool)
                    .addUserMessage(prompt);

            ObjectMapper mapper = new ObjectMapper();

            while (true) {
                ChatCompletion response = client.chat().completions().create(builder.build());

                if (response.choices().isEmpty()) {
                    throw new RuntimeException("no choices in response");
                }

                ChatCompletionMessage message = response.choices().get(0).message();
                builder.addMessage(message);

                List<ChatCompletionMessageToolCall> toolCalls = message.toolCalls().orElse(List.of());

                if (toolCalls.isEmpty()) {
                    System.out.print(message.content().orElse(""));
                    break;
                }

                for (ChatCompletionMessageToolCall toolCall : toolCalls) {
                    String functionName = toolCall.function().name();
                    String argumentsJson = toolCall.function().arguments();
                    String result;

                    try {
                        JsonNode argsNode = mapper.readTree(argumentsJson);

                        if ("Read".equalsIgnoreCase(functionName)) {
                            String filePath = argsNode.get("file_path").asText();
                            result = Files.readString(Path.of(filePath));

                        } else if ("Write".equalsIgnoreCase(functionName)) {
                            String filePath = argsNode.get("file_path").asText();
                            String content = argsNode.get("content").asText();

                            Path path = Path.of(filePath);
                            if (path.getParent() != null) {
                                Files.createDirectories(path.getParent());
                            }
                            Files.writeString(path, content);

                            result = "Successfully wrote to " + filePath;

                        } else if ("Bash".equalsIgnoreCase(functionName)) {
                            String command = argsNode.get("command").asText();
                            result = executeShellCommand(command);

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

    private static String executeShellCommand(String command) throws Exception {
        boolean isWindows = System.getProperty("os.name").toLowerCase().contains("win");

        ProcessBuilder processBuilder;
        if (isWindows) {
            processBuilder = new ProcessBuilder("cmd.exe", "/c", command);
        } else {
            processBuilder = new ProcessBuilder("sh", "-c", command);
        }

        // Run in the current working directory (not a temp dir)
        processBuilder.directory(Path.of(System.getProperty("user.dir")).toFile());
        processBuilder.redirectErrorStream(true); // merge stdout and stderr

        Process process = processBuilder.start();

        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append(System.lineSeparator());
            }
        }

        process.waitFor();

        return output.toString();
    }
}
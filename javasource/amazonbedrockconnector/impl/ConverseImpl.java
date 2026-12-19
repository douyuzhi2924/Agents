package amazonbedrockconnector.impl;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.io.IOUtils;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mendix.core.Core;
import com.mendix.core.CoreException;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IDataType;

import amazonbedrockconnector.proxies.AbstractRequestParameter;
import amazonbedrockconnector.proxies.ChatCompletionsRequest_Extension;
import amazonbedrockconnector.proxies.ChatCompletionsResponse;
import amazonbedrockconnector.proxies.ComputerUseTool;
import amazonbedrockconnector.proxies.DecimalRequestParameter;
import amazonbedrockconnector.proxies.IntegerRequestParameter;
import amazonbedrockconnector.proxies.RequestedResponseField;
import amazonbedrockconnector.proxies.StringRequestParameter;
import genaicommons.impl.FunctionImpl;
import genaicommons.impl.FunctionMappingImpl;
import genaicommons.proxies.ENUM_FileType;
import genaicommons.proxies.ENUM_MessageRole;
import genaicommons.proxies.ENUM_ToolChoice;
import genaicommons.proxies.Computer;
import genaicommons.proxies.FileCollection;
import genaicommons.proxies.FileContent;
import genaicommons.proxies.Request;
import genaicommons.proxies.StopSequence;
import genaicommons.proxies.Tool;
import genaicommons.proxies.ToolCall;
import genaicommons.proxies.ToolCollection;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.document.Document.ListBuilder;
import software.amazon.awssdk.core.document.Document.MapBuilder;
import software.amazon.awssdk.services.bedrockruntime.model.AnyToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.AutoToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentSource;
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ImageSource;
import software.amazon.awssdk.services.bedrockruntime.model.InferenceConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SpecificToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock.Builder;

// Shared request-building and response leaf helpers for both Converse (sync) and ConverseStream (async).
// ConverseStreamRequest.Builder and ConverseRequest.Builder expose the same setter shapes
// (.messages/.system/.inferenceConfig/.toolConfig/.additionalModelRequestFields/.additionalModelResponseFieldPaths)
// even though they're unrelated types, so the sub-objects built here plug into either builder.
public class ConverseImpl {
	private static final MxLogger LOGGER = new MxLogger(ConverseImpl.class);
	private static final ObjectMapper MAPPER = new ObjectMapper();

	// ===== Request Mapping =====

	// Getting aws InferenceConfiguration object
	public static InferenceConfiguration getAwsInferenceConfig(Request commonRequest) throws CoreException {
		LOGGER.debug("Getting aws inference config.");
		var builder = InferenceConfiguration.builder();

		if (commonRequest.getMaxTokens() != null) {
			builder.maxTokens(commonRequest.getMaxTokens());
		}

		if (commonRequest.getTemperature() != null) {
			builder.temperature(commonRequest.getTemperature().floatValue());
		}

		if (commonRequest.getTopP() != null) {
			builder.topP(commonRequest.getTopP().floatValue());
		}

		List<StopSequence> mxStopSequences = commonRequest.getRequest_StopSequence();
		if (mxStopSequences.size() > 0) {
			List<String> stopSequences = mxStopSequences.stream().map(mxSeq -> mxSeq.getSequence())
					.collect(Collectors.toList());
			builder.stopSequences(stopSequences);
		}

		return builder.build();
	}

	// Getting System Prompt
	public static SystemContentBlock getAwsSystemPrompt(Request commonRequest) {
		LOGGER.debug("Getting aws system prompt.");
		var builder = SystemContentBlock.builder();
		builder.text(commonRequest.getSystemPrompt());

		return builder.build();
	}

	public static boolean hasAdditionalRequestParams(ChatCompletionsRequest_Extension converseRequest) throws CoreException {
		List<AbstractRequestParameter> abstractParams = converseRequest.getChatCompletionsRequest_Extension_AbstractRequestParameter();
		return abstractParams.size() > 0;
	}

	// Getting additional request params dependent on type
	public static Document getAdditionalRequestParams(ChatCompletionsRequest_Extension converseRequest, IContext ctx) throws CoreException {
		LOGGER.debug("Getting additional request parameters");
		List<AbstractRequestParameter> abstractParams = converseRequest.getChatCompletionsRequest_Extension_AbstractRequestParameter();
		List<ComputerUseTool> computerUseToolParams = new ArrayList<ComputerUseTool>();

		var builder = Document.mapBuilder();

		for (AbstractRequestParameter param : abstractParams) {

			if (param instanceof StringRequestParameter) {
				StringRequestParameter strParam = (StringRequestParameter) param;
				builder.putString(strParam.getKey(), strParam.getValue());
				continue;
			}

			if (param instanceof IntegerRequestParameter) {
				IntegerRequestParameter intParam = (IntegerRequestParameter) param;
				builder.putNumber(intParam.getKey(), intParam.getValue());
				continue;
			}

			if (param instanceof DecimalRequestParameter) {
				DecimalRequestParameter decParam = (DecimalRequestParameter) param;
				builder.putNumber(decParam.getKey(), decParam.getValue());
				continue;
			}

			if (param instanceof ComputerUseTool) {
				computerUseToolParams.add(ComputerUseTool.initialize(ctx, param.getMendixObject()));
				continue;
			}

			// If object is not of a supported type
			LOGGER.error("Skipping invalid additional request parameter. To add additional request parameters use 'StringRequestParameter', 'DecimalRequestParameter' or 'IntegerRequestParameter' entities.");

		}

		if (computerUseToolParams.size() > 0) {
			addComputerUse(builder, computerUseToolParams);
		}

		return builder.build();
	}

	// Adding computer use tool and setting additional request params dependent on type
	private static void addComputerUse(MapBuilder mainBuilder, List<ComputerUseTool> computerUseToolParams) throws CoreException {

		var listBuilder = Document.listBuilder();

		for (ComputerUseTool computerUseParam : computerUseToolParams) {

			var builder = Document.mapBuilder();

			List<AbstractRequestParameter> abstractParams = computerUseParam.getComputerUseTool_AbstractRequestParameter();

			for (AbstractRequestParameter param : abstractParams) {

				if (param instanceof StringRequestParameter) {
					StringRequestParameter strParam = (StringRequestParameter) param;
					builder.putString(strParam.getKey(), strParam.getValue());
					continue;
				}

				if (param instanceof IntegerRequestParameter) {
					IntegerRequestParameter intParam = (IntegerRequestParameter) param;
					builder.putNumber(intParam.getKey(), intParam.getValue());
					continue;
				}

				if (param instanceof DecimalRequestParameter) {
					DecimalRequestParameter decParam = (DecimalRequestParameter) param;
					builder.putNumber(decParam.getKey(), decParam.getValue());
					continue;
				}

				// If object is not of a supported type
				LOGGER.error("Skipping invalid additional request parameter. To add additional request parameters use 'StringRequestParameter', 'DecimalRequestParameter' or 'IntegerRequestParameter' entities.");

			}
			listBuilder.addDocument(builder.build());
		}
		mainBuilder.putDocument("tools", listBuilder.build());
		var builder_anthropic = Document.listBuilder();
		builder_anthropic.addString("computer-use-2025-01-24");
		mainBuilder.putDocument("anthropic_beta", builder_anthropic.build());
	}

	public static boolean hasAdditionalResponseFieldRequests(ChatCompletionsRequest_Extension converseRequest) throws CoreException {
		List<amazonbedrockconnector.proxies.ResponseFieldRequest> responseFields = converseRequest.getChatCompletionsRequest_Extension_ResponseFieldRequest();
		return responseFields.size() > 0;
	}

	// Getting additional response field requests as list of strings
	// These must be a list of valid JsonPointer Strings, which indicate where in the Json hierachy the requested value resides
	public static List<String> getAdditionalResponseFields(ChatCompletionsRequest_Extension converseRequest) throws CoreException {
		LOGGER.debug("Getting additional response field requests");
		return converseRequest.getChatCompletionsRequest_Extension_ResponseFieldRequest().stream()
				.map(obj -> getJsonPointer(obj.getFieldName()))
				.collect(Collectors.toList());
	}

	// Helper to create valid Json Pointer
	private static String getJsonPointer(String fieldName) {
		if (fieldName.startsWith("/")) {
			return fieldName;
		} else {
			return String.format("/%s", fieldName);
		}
	}

	// Mapping every Mendix Message to a AWS Message
	public static List<Message> getAwsMessages(Request commonRequest, IContext ctx) throws CoreException, MalformedURLException, URISyntaxException, IOException {
		List<Message> awsMessages = new ArrayList<>();

		List<genaicommons.proxies.Message> mxMessages = getMxMessagesSorted(commonRequest, ctx);

		LOGGER.debug("MX Messages: ", mxMessages);

		for (int i = 0; i < mxMessages.size(); i++) {
			genaicommons.proxies.Message mxMsg = mxMessages.get(i);

			// Checking if this message can be skipped
			// This is the case if it's a subsequent tool_result message
			// In this case it has been mapped to the contents of the previous message already
			if (skipMessage(mxMsg, mxMessages, i)) {
				LOGGER.debug("Skipping Message", mxMsg);
				continue;
			}

			// Handle multiple consecutive tool result messages by combining them
			if (isToolResultMessage(mxMsg)) {
				List<ContentBlock> toolResultContents = new ArrayList<>();
				toolResultContents.add(getToolResultContent(mxMsg));

				// Collect all subsequent tool result messages
				while ((i + 1) < mxMessages.size() && isToolResultMessage(mxMessages.get(i + 1))) {
					i++;
					toolResultContents.add(getToolResultContent(mxMessages.get(i)));
				}

				Message awsMsg = Message.builder()
						.role(getAwsMessageRole(mxMsg))
						.content(toolResultContents)
						.build();
				awsMessages.add(awsMsg);
			} else {
				Message awsMsg = getAwsMessage(mxMsg, mxMessages, i);
				awsMessages.add(awsMsg);
			}
		}

		return awsMessages;
	}

	// Use the existing association order to keep tool-use/tool-result sequencing intact
	private static List<genaicommons.proxies.Message> getMxMessagesSorted(Request commonRequest, IContext ctx) throws CoreException {
		return Core.retrieveByPath(ctx, commonRequest.getMendixObject(), Request.MemberNames.Request_Message.toString())
				.stream().map(mxObj -> genaicommons.proxies.Message.initialize(ctx, mxObj))
				.collect(Collectors.toList());
	}

	// Check if a message contains a tool call (= is a tool result message)
	private static boolean isToolResultMessage(genaicommons.proxies.Message msg) {
		return msg.getToolCallId() != null && !msg.getToolCallId().isBlank();
	}

	// Check if a message needs to be skipped because it's contents have been mapped to a previous message
	private static boolean skipMessage(genaicommons.proxies.Message mxMsg, List<genaicommons.proxies.Message> messages, int i) {

		boolean skip = false;

		if (i != 0) {
			if (isToolResultMessage(mxMsg)) {
				genaicommons.proxies.Message previous = messages.get(i - 1);
				if (isToolResultMessage(previous)) {
					skip = true;
				}
			}
		}

		return skip;
	}

	// Method to map a Mx Message to the correct type of aws message
	private static Message getAwsMessage(genaicommons.proxies.Message mxMsg, List<genaicommons.proxies.Message> mxMessages, int i) throws CoreException, MalformedURLException, URISyntaxException, IOException {
		software.amazon.awssdk.services.bedrockruntime.model.Message.Builder msgBuilder = Message.builder()
				.role(getAwsMessageRole(mxMsg));

		List<ContentBlock> contentBlockList = new ArrayList<>();

		// Message has a FileCollection with FileContent(s). Note: Computer Use Tool messages can also contain a file collection
		if (hasFiles(mxMsg)) {
			LOGGER.debug("Message with Files found");

			// Check if a message content is present it can be added as a separate text content.
			if (mxMsg.getContent() != null && !mxMsg.getContent().isBlank()) {
				ContentBlock textContent = getTextContent(mxMsg.getContent());
				contentBlockList.add(textContent);
			}

			// Adding file content for each file
			List<FileContent> files = getFiles(mxMsg);
			for (FileContent file : files) {

				// Adding additional text content of filename as text content
				if (file.getFileName() != null && !file.getFileName().isBlank()) {
					ContentBlock fileName = getTextContent(file.getFileName());
					contentBlockList.add(fileName);
				}

				if (file.getTextContent() != null && !file.getTextContent().isBlank()) {
					ContentBlock imgTextContent = getTextContent(file.getTextContent());
					contentBlockList.add(imgTextContent);
				}

				// Checking if file is image or document
				// Then creating the corresponding content block types for it
				ENUM_FileType fileType = file.getFileType();
				if (fileType != null) {

					switch (fileType) {
					case image: {
						ContentBlock imageContentBlock = getImageContent(file);
						if (imageContentBlock != null) {
							contentBlockList.add(imageContentBlock);
						}
						break;
					}
					case document: {
						ContentBlock documentContentBlock = getDocumentContent(file);
						contentBlockList.add(documentContentBlock);
						break;
					}
					default:
						LOGGER.warn("Unsupported FileContent FileType found in request.");
						break;
					}
				} else {
					LOGGER.error("FileContent with empty FileType found in request.");
				}

			}

			// A Message requesting the use of tool (function call)
		} else if (hasToolUse(mxMsg)) {
			// If content is present, this contains the reasoning process
			// Is mapped as additional text content
			if (mxMsg.getContent() != null && !mxMsg.getContent().isBlank()) {
				ContentBlock textContent = getTextContent(mxMsg.getContent());
				contentBlockList.add(textContent);
			}

			List<ToolCall> toolCalls = mxMsg.getMessage_ToolCall();
			for (ToolCall toolCall : toolCalls) {
				ContentBlock toolUseContent = getToolUseContent(toolCall);
				contentBlockList.add(toolUseContent);
			}

			// Normal text message
		} else {
			ContentBlock textContent = getTextContent(mxMsg.getContent());
			contentBlockList.add(textContent);
		}

		msgBuilder.content(contentBlockList);
		return msgBuilder.build();
	}

	private static String getAwsMessageRole(genaicommons.proxies.Message mxMsg) {
		if (mxMsg.getRole() == ENUM_MessageRole.tool) {
			return ENUM_MessageRole.user.name(); //Tool message is mapped to user message for converse
		} else {
			return mxMsg.getRole().name();
		}
	}

	// Check if the message has images
	private static boolean hasFiles(genaicommons.proxies.Message mxMsg) throws CoreException {
		FileCollection fileCol = mxMsg.getMessage_FileCollection();
		if (fileCol == null) {
			return false;
		}

		List<FileContent> fileContents = fileCol.getFileCollection_FileContent();
		if (fileContents.size() == 0) {
			return false;
		}

		return true;
	}

	private static ContentBlock getDocumentContent(FileContent doc) {
		// Creating document content block
		// Using fixed name because this field is vulnerable to prompt injection
		// source is fileContent attribute as byte[] from base64 string
		String format = getFileExtension(doc);
		DocumentSource source = getDocSource(doc);

		DocumentBlock docBlock = DocumentBlock.builder()
				.format(format)
				.name(doc.getFileName())
				.source(source)
				.build();

		return ContentBlock.builder()
				.document(docBlock)
				.build();
	}

	private static String getFileExtension(FileContent fc) {
		String extension = fc.getFileExtension();
		if (extension == null || extension.isBlank()) {
			LOGGER.error("FileContent with empty FileExtension found in request.");
			return null;
		}

		return extension;
	}

	private static DocumentSource getDocSource(FileContent doc) {
		byte[] bytes = Base64.getDecoder().decode(doc.getFileContent());
		software.amazon.awssdk.services.bedrockruntime.model.DocumentSource.Builder builder = DocumentSource.builder()
				.bytes(SdkBytes.fromByteArray(bytes));
		return builder.build();
	}

	// Helper to get all Image FileContent objects from a message
	private static List<FileContent> getFiles(genaicommons.proxies.Message mxMsg) throws CoreException {
		return mxMsg.getMessage_FileCollection().getFileCollection_FileContent();
	}

	// Creating a Content Block with text
	private static ContentBlock getTextContent(String text) {
		return ContentBlock.builder().text(text).build();
	}

	// Method to call one of the two Image Content Methods
	// Different methods for FileContent as Base64 vs URL
	private static ContentBlock getImageContent(FileContent mxImage) throws CoreException, MalformedURLException, URISyntaxException, IOException {
		switch (mxImage.getContentType()) {
		case Base64: {
			return getImageContentBase64(mxImage);
		}
		case Url: {
			return getImageContentURI(mxImage);
		}
		default:
			LOGGER.error("Unknown Image ContentType: " + mxImage.getContentType());
			return null;
		}
	}

	// ContentBlock with image
	private static ContentBlock getImageContentBlock(String format, byte[] bytes) {
		software.amazon.awssdk.services.bedrockruntime.model.ImageBlock.Builder imageBuilder = ImageBlock.builder()
				.format(format);

		software.amazon.awssdk.services.bedrockruntime.model.ImageSource.Builder imageSourceBuilder = ImageSource.builder()
				.bytes(SdkBytes.fromByteArray(bytes));

		imageBuilder.source(imageSourceBuilder.build());

		return ContentBlock.builder().image(imageBuilder.build()).build();
	}

	private static ContentBlock getImageContentBase64(FileContent mxImage) {
		String format = getImageExtension(mxImage);
		byte[] bytes = Base64.getDecoder().decode(mxImage.getFileContent());

		return getImageContentBlock(format, bytes);
	}

	// Handling an image that is only present as a URL
	// Getting the bytes and the format
	private static ContentBlock getImageContentURI(FileContent mxImage) throws URISyntaxException, MalformedURLException, IOException {
		URL url = new java.net.URI(mxImage.getFileContent()).toURL();

		try (InputStream is = url.openStream()) {

			byte[] imageBytes = IOUtils.toByteArray(is);

			String format;
			if (mxImage.getFileExtension() != null && !mxImage.getFileExtension().isBlank()) {
				format = getFileExtension(mxImage);
			} else {
				format = getFormatFromURL(url);
			}

			return getImageContentBlock(format, imageBytes);
		}
	}

	// Bedrock accetps "jpeg", not "jpg"
	private static String getImageExtension(FileContent fc) {
		String extension = getFileExtension(fc);
		if (extension != null && extension.equals("jpg")) {
			extension = "jpeg";
		}
		return extension;
	}

	// Image Format from URL
	private static String getFormatFromURL(URL url) throws MalformedURLException {
		String file = url.getFile();
		String format = file.substring(file.lastIndexOf(".") + 1);
		if (format.equals("jpg")) {
			format = "jpeg";
		}
		return format;
	}

	// Content Block with tool result
	private static ContentBlock getToolResultContent(genaicommons.proxies.Message mxMsg) {
		Document.MapBuilder toolResultJsonBuilder = Document.mapBuilder();
		if (mxMsg.getContent() == null) {
			toolResultJsonBuilder.putNull("result");
		} else {
			toolResultJsonBuilder.putString("result", mxMsg.getContent());
		}

		software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock.Builder toolResultContentBuilder = ToolResultContentBlock.builder()
				.json(toolResultJsonBuilder.build());

		software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock.Builder toolResultBuilder = ToolResultBlock.builder()
				.toolUseId(mxMsg.getToolCallId())
				.content(toolResultContentBuilder.build());

		return ContentBlock.builder().toolResult(toolResultBuilder.build()).build();
	}

	// ContentBlock with tool use
	// Needed when the LLM is requesting a function call
	private static ContentBlock getToolUseContent(ToolCall mxToolCall) throws CoreException, JsonMappingException, JsonProcessingException {
		Builder builder = ToolUseBlock.builder()
				.name(mxToolCall.getName())
				.toolUseId(mxToolCall.getToolCallId());

		String toolInput = mxToolCall.getInput();
		if (toolInput != null && !toolInput.isBlank()) {
			try {
				builder.input(jsonNodeToDocument(MAPPER.readTree(toolInput)));
			} catch (Exception e) {
				LOGGER.warn("Invalid tool input JSON for tool call '" + mxToolCall.getToolCallId() + "'. Falling back to empty input. Error: " + e.getMessage());
				builder.input(Document.mapBuilder().build());
			}
		} else {
			builder.input(Document.mapBuilder().build());
		}

		return ContentBlock.builder().toolUse(builder.build()).build();
	}

	// Adding the available tools to the request
	public static ToolConfiguration getAwsToolConfig(Request commonRequest, IContext ctx) throws CoreException, JsonProcessingException {
		var builder = ToolConfiguration.builder();
		List<software.amazon.awssdk.services.bedrockruntime.model.Tool> awsTools = getAwsTools(commonRequest);
		builder.tools(awsTools);

		ENUM_ToolChoice toolChoice = commonRequest.getToolChoice();
		if (toolChoice == null) {
			return builder.build();
		}

		switch (toolChoice) {
			//"tool" choice can only be used once for the same function to prevent infinity loops
			case tool:
				if (commonRequest.getToolChoice() == ENUM_ToolChoice.tool) {
					if (hasToolChoice(commonRequest)) {
						Tool toolChoiceTool = commonRequest.getRequest_ToolCollection().getToolCollection_ToolChoice();
						if (!FunctionMappingImpl.isToolRecall(commonRequest, toolChoiceTool.getName(), ctx)) {
							ToolChoice awsToolChoice = getAwsToolChoice(toolChoiceTool);
							builder.toolChoice(awsToolChoice);
						}
					}
				}
				break;

			//"any" choice can only be used once at the first iteration to prevent infinity loops
			case any:
				if (FunctionMappingImpl.getToolCallMessages(commonRequest, ctx).size() == 0) {
					//any
					ToolChoice awsToolChoiceAny = ToolChoice.builder()
							.any(AnyToolChoice.builder().build())
							.build();
					builder.toolChoice(awsToolChoiceAny);
				}
				break;

			//"auto" let's the model choose if a tool needs to be called
			case auto:
				ToolChoice awsToolChoiceAuto = ToolChoice.builder()
						.auto(AutoToolChoice.builder().build())
						.build();
				builder.toolChoice(awsToolChoiceAuto);
				break;

			default:
				LOGGER.warn(("Unknown type for ToolChoice: " + toolChoice.toString()));
				break;
		}
		return builder.build();
	}

	// Check if the request contains any tools
	public static boolean hasTools(Request commonRequest) throws CoreException {
		ToolCollection toolCol = commonRequest.getRequest_ToolCollection();
		if (toolCol == null) {
			return false;
		}

		List<Tool> tools = toolCol.getToolCollection_Tool();
		return tools.size() > 0;
	}

	// Check if the request has specified a tool choice
	private static boolean hasToolChoice(Request commonRequest) throws CoreException {
		ToolCollection toolCol = commonRequest.getRequest_ToolCollection();
		if (toolCol == null) {
			return false;
		}

		Tool toolCall = toolCol.getToolCollection_ToolChoice();
		return toolCall != null;
	}

	// Check if message has Tool Call objects associated
	private static boolean hasToolUse(genaicommons.proxies.Message mxMsg) throws CoreException {
		List<ToolCall> toolCalls = mxMsg.getMessage_ToolCall();
		return toolCalls.size() > 0;
	}

	// Getting list of aws Tool objects
	private static List<software.amazon.awssdk.services.bedrockruntime.model.Tool> getAwsTools(Request commonRequest) throws CoreException, JsonProcessingException {
		List<Tool> mxTools = commonRequest.getRequest_ToolCollection().getToolCollection_Tool();
		List<software.amazon.awssdk.services.bedrockruntime.model.Tool> awsTools = new ArrayList<>();
		Boolean hasComputerTool = false;
		for (Tool mxTool : mxTools) {
			//Skipping computer use tools, because they are added as additional request parameters
			if (mxTool.getMendixObject().getMetaObject().isSubClassOf(Computer.entityName)) {
				hasComputerTool = true;
				continue;
			}
			software.amazon.awssdk.services.bedrockruntime.model.Tool awsTool = getAwsTool(mxTool);
			awsTools.add(awsTool);
		}

		//Add a dummy tool so that a toolconfig is created and the API does not return errors about a missing toolconfig in the agent loop
		//This is only needed when a computer tool is added while no other tools are present
		if (awsTools.size() == 0 && hasComputerTool) {
			software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification.Builder toolSpecBuilder = ToolSpecification.builder()
					.name("Dummy")
					.description("Do not use this tool.")
					.inputSchema(createEmptyToolInputSchema());
			awsTools.add(software.amazon.awssdk.services.bedrockruntime.model.Tool.builder().toolSpec(toolSpecBuilder.build()).build());
		}

		if (awsTools.size() > 0)
			return awsTools;
		return null;
	}

	// Mapping Mendix Tool to aws tool
	private static software.amazon.awssdk.services.bedrockruntime.model.Tool getAwsTool(Tool mxTool) throws JsonProcessingException, CoreException {
		ToolInputSchema inputSchema = getToolInputSchema(mxTool);

		software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification toolSpec = ToolSpecification.builder()
				.name(mxTool.getName())
				.description(mxTool.getDescription())
				.inputSchema(inputSchema)
				.build();

		LOGGER.debug("Built ToolSpecification for '" + mxTool.getName() + "': " + toolSpec.toString());

		return software.amazon.awssdk.services.bedrockruntime.model.Tool.builder().toolSpec(toolSpec).build();
	}

	// Getting the Input Schema of a Tool
	private static ToolInputSchema getToolInputSchema(Tool mxTool) throws JsonProcessingException, CoreException {
		// Check if the tool has a pre-defined JSON schema, otherwise automatic generation
		String jsonSchemaString = mxTool.getSchema();
		if (jsonSchemaString != null && !jsonSchemaString.trim().isEmpty()) {
			// Quick check: valid JSON objects/arrays must start with '{' or '['
			if (jsonSchemaString.startsWith("{") || jsonSchemaString.startsWith("[")) {
				try {
					// First validate it's valid JSON and parse it with Jackson
					JsonNode jsonNode = MAPPER.readTree(jsonSchemaString);

					// For tool schemas, we need an object (not array or primitive)
					if (!jsonNode.isObject()) {
						LOGGER.warn("Tool schema must be a JSON object, not array or primitive. Tool: " + mxTool.getName());
						// Fall through to automatic schema generation
					} else {
						// Convert JsonNode to AWS Document structure
						Document json = jsonNodeToDocument(jsonNode);
						return ToolInputSchema.builder().json(json).build();
					}
				} catch (Exception e) {
					LOGGER.warn("Failed to parse tool JSON schema for tool '" + mxTool.getName() + "', falling back to automatic generation. Error: " + e.getMessage());
					LOGGER.debug("Invalid schema content: " + jsonSchemaString);
					// Fall through to automatic schema generation
				}
			} else {
				LOGGER.warn("Schema field for tool '" + mxTool.getName() + "' is not valid JSON (must start with '{' or '['). It appears to be a Java object toString(). Please serialize the schema to JSON before storing it.");
				LOGGER.debug("Non-JSON schema content: " + jsonSchemaString);
				// Fall through to automatic schema generation
			}
		}

		// Fallback to automatic schema generation
		// All Tools to be called are function objects
		Map<String, IDataType> parameterList = genaicommons.impl.FunctionMappingImpl.getInputParametersForModel(mxTool.getMicroflow());
		if (parameterList == null || parameterList.entrySet().isEmpty()) {
			LOGGER.debug("Function Microflow without input parameter");
			return createEmptyToolInputSchema();
		}

		// Must be created using Document.mapBuilder()
		Document.MapBuilder propertiesBuilder = Document.mapBuilder();
		Document.ListBuilder requiredBuilder = Document.listBuilder();

		setPropertiesForMicroflowTool(parameterList, propertiesBuilder, requiredBuilder);

		//Build both outside of loop to be added to final json field
		Document properties = propertiesBuilder.build();
		Document required = requiredBuilder.build();

		Document json = Document.mapBuilder()
				.putString("type", "object")
				.putDocument("properties", properties)
				.putDocument("required", required)
				.build();

		return ToolInputSchema.builder().json(json).build();
	}

	// If the microflow is the actual tool microflow
	private static void setPropertiesForMicroflowTool(Map<String, IDataType> parameterList,
			MapBuilder propertiesBuilder, ListBuilder requiredBuilder) {

		//Loop over parameters of microflow to add properties and required Document
		for (Entry<String, IDataType> param : parameterList.entrySet()) {
			String type = FunctionImpl.parameterGetType(param);
			String paramName = param.getKey();

			MapBuilder inputBuilder = Document.mapBuilder();

			// For Enum types, expose the possible keys with a listBuilder Document
			if (type == "enum") {
				Set<String> enumKeySet = param.getValue().getEnumeration().getEnumValues().keySet();
				ListBuilder inputDocumentBuilderEnum = Document.listBuilder();
				for (String enumKey : enumKeySet) {
					inputDocumentBuilderEnum.addString(enumKey);
				}
				inputBuilder.putDocument(type, inputDocumentBuilderEnum.build());

			} else {
				inputBuilder.putString("type", type);
			}
			Document input = inputBuilder.build();

			propertiesBuilder.putDocument(paramName, input);
			requiredBuilder.addString(paramName);
		}
	}

	private static ToolInputSchema createEmptyToolInputSchema() {
		Document json = Document.mapBuilder()
				.putString("type", "object")
				.build();

		return ToolInputSchema.builder().json(json).build();
	}

	// Getting aws Tool Choice set to the name of the specified tool choice tool
	private static ToolChoice getAwsToolChoice(Tool mxTool) {
		var specificBuilder = SpecificToolChoice.builder()
				.name(mxTool.getName());

		return ToolChoice.builder().tool(specificBuilder.build()).build();
	}

	// Convert Jackson JsonNode to AWS SDK Document
	// This handles any valid JSON structure including nested objects/arrays
	public static Document jsonNodeToDocument(JsonNode node) {
		if (node.isObject()) {
			Document.MapBuilder mapBuilder = Document.mapBuilder();
			node.properties().forEach(entry -> {
				String key = entry.getKey();
				JsonNode value = entry.getValue();

				if (value.isTextual()) {
					mapBuilder.putString(key, value.asText());
				} else if (value.isIntegralNumber()) {
					// Preserve integers (important for JSON Schema minimum/maximum)
					mapBuilder.putNumber(key, value.asLong());
				} else if (value.isNumber()) {
					// Floating point numbers
					mapBuilder.putNumber(key, value.asDouble());
				} else if (value.isBoolean()) {
					mapBuilder.putBoolean(key, value.asBoolean());
				} else if (value.isNull()) {
					mapBuilder.putNull(key);
				} else if (value.isArray() || value.isObject()) {
					mapBuilder.putDocument(key, jsonNodeToDocument(value));
				} else {
					// Fallback: convert unknown types to string
					LOGGER.warn("Unknown JSON node type for key '" + key + "', converting to string: " + value.getNodeType());
					mapBuilder.putString(key, value.toString());
				}
			});
			return mapBuilder.build();
		} else if (node.isArray()) {
			Document.ListBuilder listBuilder = Document.listBuilder();
			node.elements().forEachRemaining(element -> {
				if (element.isTextual()) {
					listBuilder.addString(element.asText());
				} else if (element.isIntegralNumber()) {
					listBuilder.addNumber(element.asLong());
				} else if (element.isNumber()) {
					listBuilder.addNumber(element.asDouble());
				} else if (element.isBoolean()) {
					listBuilder.addBoolean(element.asBoolean());
				} else if (element.isNull()) {
					listBuilder.addNull();
				} else if (element.isArray() || element.isObject()) {
					listBuilder.addDocument(jsonNodeToDocument(element));
				} else {
					// Fallback for unknown types
					listBuilder.addString(element.toString());
				}
			});
			return listBuilder.build();
		} else if (node.isTextual()) {
			return Document.fromString(node.asText());
		} else if (node.isIntegralNumber()) {
			return Document.fromNumber(node.asLong());
		} else if (node.isNumber()) {
			return Document.fromNumber(node.asDouble());
		} else if (node.isBoolean()) {
			return Document.fromBoolean(node.asBoolean());
		} else if (node.isNull()) {
			return Document.fromNull();
		} else {
			// Fallback for any other type
			return Document.fromString(node.toString());
		}
	}

	// ===== Response Mapping =====

	// Extract the role enumeration value from the awsMessage object
	public static ENUM_MessageRole getMessageRole(ConversationRole role) throws java.lang.IllegalStateException {
		switch (role) {
			case USER:
			case ASSISTANT:
				return ENUM_MessageRole.valueOf(role.toString());
			default:
				LOGGER.error("A role unknown to the SDK version has been retrieved.");
				return null;
		}
	}

	// Setting text content
	public static void setMessageTextContent(genaicommons.proxies.Message mxMessage, String textContent) {
		if (mxMessage.getContent() == null || mxMessage.getContent().isBlank()) {
			mxMessage.setContent(textContent);
		} else {
			mxMessage.setContent(mxMessage.getContent() + " \n " + textContent);
		}
	}

	// Creates a new ToolCall proxy with name and id set; input is set separately since
	// the non-streaming and streaming response shapes populate it differently (Document vs raw JSON string deltas).
	public static ToolCall createToolCall(IContext ctx, String name, String toolCallId) {
		ToolCall mxToolCall = new ToolCall(ctx);
		mxToolCall.setName(name);
		mxToolCall.setToolCallId(toolCallId);
		return mxToolCall;
	}

	public static void setMxResponseExtension(IContext ctx, Document awsDoc, ChatCompletionsResponse mxResponse) {

		Map<String, Document> map = awsDoc.asMap();

		for (Map.Entry<String, Document> entry : map.entrySet()) {
			RequestedResponseField responseField = new RequestedResponseField(ctx);
			responseField.setKey(entry.getKey());
			responseField.setValue(entry.getValue().toString());
			responseField.setRequestedResponseField_ChatCompletionsResponse(mxResponse);
		}
	}

	public static String documentToJson(Document document) throws JsonProcessingException {
		return MAPPER.writeValueAsString(documentToJavaValue(document));
	}

	private static Object documentToJavaValue(Document document) {
		if (document == null || document.isNull()) {
			return null;
		}

		if (document.isMap()) {
			Map<String, Object> values = new java.util.LinkedHashMap<>();
			for (Entry<String, Document> entry : document.asMap().entrySet()) {
				values.put(entry.getKey(), documentToJavaValue(entry.getValue()));
			}
			return values;
		}

		if (document.isList()) {
			List<Object> values = new ArrayList<>();
			for (Document item : document.asList()) {
				values.add(documentToJavaValue(item));
			}
			return values;
		}

		if (document.isBoolean()) {
			return document.asBoolean();
		}

		if (document.isString()) {
			return document.asString();
		}

		if (document.isNumber()) {
			return document.asNumber().bigDecimalValue();
		}

		LOGGER.warn("Unsupported AWS Document type encountered during tool input serialization. Falling back to string value.");
		return document.toString();
	}
}

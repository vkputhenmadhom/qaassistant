---
title: Bedrock Converse API
source: bedrock-converse-api.md
---

# Bedrock Converse API

## What it is
The Converse API is a way to send messages to a model on Amazon Bedrock and get responses back.
Its main advantage is that the request looks the same no matter which model you call.
You can switch from an Amazon Nova model to a Claude model by changing only the model ID.

The Converse API lives on the `bedrock-runtime` endpoint, not on the `bedrock` control-plane endpoint.

## The two operations
- **Converse** returns the whole response at once.
- **ConverseStream** returns the response piece by piece while it is being generated.

The older operations, **InvokeModel** and **InvokeModelWithResponseStream**, still work.
With them, each model provider has its own request and response format, so your code must change when you change models.

## How a request is built
- `messages`: the conversation so far, each with a role (`user` or `assistant`).
- `system`: the system prompt, sent separately from the messages.
- `inferenceConfig`: common settings such as `maxTokens`, `temperature`, `topP` and `stopSequences`.
- `additionalModelRequestFields`: settings that only one model supports.

The API does not remember earlier turns. For a multi-turn chat, you send the full history with every request,
so longer conversations cost more input tokens.

## What comes back
- The response text.
- `usage`: `inputTokens` and `outputTokens`, which you can use to calculate cost.
- `stopReason`: why the model stopped, for example `end_turn` (finished normally), `max_tokens` (hit the limit),
  `tool_use` (wants to call a tool) or `guardrail_intervened`.

## Extra features
The Converse API supports tool use (function calling) and Bedrock Guardrails directly in the request.
It does not support embeddings; those still use InvokeModel.

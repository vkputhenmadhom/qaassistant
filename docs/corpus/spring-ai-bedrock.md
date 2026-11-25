---
title: Spring AI Bedrock Integration
source: spring-ai-bedrock.md
---

# Spring AI and Amazon Bedrock

## Two starters, two APIs
Spring AI uses two different Bedrock APIs, so there are two starters:
- **`spring-ai-starter-model-bedrock-converse`** for chat. All Spring AI chat calls to Bedrock go through the Converse API.
- **`spring-ai-starter-model-bedrock`** for embeddings. The Converse API cannot create embeddings,
  so Spring AI uses the older InvokeModel API for them.

Add the Spring AI BOM (`spring-ai-bom`) so all Spring AI dependencies use the same version.

## Why Spring AI moved chat to the Converse API
- One interface for every supported model; changing models needs no code changes.
- Model-specific settings can still be passed when needed.
- Built-in support for tool calling.
- Support for images and other multimodal input.
- It follows AWS's own recommendation.

## Choosing an embedding model
Embedding models are off until you pick one with `spring.ai.model.embedding`:
- `bedrock-titan` for Amazon Titan embeddings (no batch support yet)
- `bedrock-cohere` for Cohere embeddings

Each is then configured under `spring.ai.bedrock.<model>.embedding.*`, for example `spring.ai.bedrock.titan.embedding.model`.
In Spring AI 2.1.0, `spring.ai.bedrock.titan.embedding.input-type` defaults to `image`, so a text project must set it to `text`.

## Chat model settings (Spring AI 2.x)
In 2.x the chat settings sit directly under `spring.ai.bedrock.converse.chat`:
`model`, `temperature` and `max-tokens`. The older `spring.ai.bedrock.converse.chat.options.*` names are deprecated.

## Region
Set it with `spring.ai.bedrock.aws.region`. If it isn't set, Spring AI looks in this order:
1. the Java system property `aws.region`
2. the `AWS_REGION` environment variable
3. the AWS config files in `~/.aws`
4. the EC2 instance metadata service
5. otherwise it defaults to `us-east-1`

## Credentials
Spring AI looks for AWS credentials in this order:
1. `spring.ai.bedrock.aws.access-key` and `spring.ai.bedrock.aws.secret-key`
2. a named profile from `spring.ai.bedrock.aws.profile.name` (using `~/.aws/credentials` and `~/.aws/config` unless other paths are set)
3. the Java system properties `aws.accessKeyId` and `aws.secretAccessKey`
4. the environment variables `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`
5. web identity tokens
6. the default credentials file `~/.aws/credentials`
7. container credentials (ECS)
8. EC2 instance profile credentials

Putting keys in properties is the least safe option. A profile or an IAM role is better.
You can also define your own `AwsCredentialsProvider` and `AwsRegionProvider` beans, which is how
Spring AI works alongside Spring Cloud AWS.

## Other settings
`spring.ai.bedrock.aws.timeout` sets how long to wait for Bedrock (for example `10m`).
Model access is managed in the Bedrock console's model catalog.

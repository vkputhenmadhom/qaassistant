---
title: Bedrock Guardrails
source: bedrock-guardrails.md
---

# Bedrock Guardrails

## What they are
A guardrail is a set of safety rules that Amazon Bedrock checks on the text going into a model and the text coming out.
You create a guardrail once and can apply it to any model.
It also works for models outside Bedrock, such as self-hosted or third-party models, through the **ApplyGuardrail** API.

AWS says guardrails block up to 88% of harmful content, and that Automated Reasoning checks explain their decisions with 99% accuracy.
These are AWS's own figures.

## The six policies
1. **Content filters**: detect harmful categories such as hate, insults, sexual content, violence and misconduct,
   each with a strength of NONE, LOW, MEDIUM or HIGH. This includes the **prompt attack** filter,
   which catches jailbreaks and prompt injection in the user's input.
2. **Denied topics**: topics you describe in plain language with a few example phrases, such as "investment advice".
3. **Word filters**: exact words or phrases to block, plus a managed profanity list.
4. **Sensitive information filters**: find PII such as email addresses, phone numbers and credit card numbers.
   For each type you choose to **block** the request or **mask** the value (replace it with a placeholder).
   You can also add your own regex patterns.
5. **Contextual grounding check**: flags answers that are not supported by the source documents or that don't answer the question.
   Useful for RAG.
6. **Automated Reasoning checks**: check answers against formal rules you define, and explain why an answer passed or failed.

Newer versions also look for harmful content, injection attempts and PII inside code.

## How you use one
- Create the guardrail, then publish a numbered **version**. Your app refers to the guardrail ID plus a version.
  The unpublished copy is called the DRAFT.
- Either attach it to a model call (for example in the Converse API), or call **ApplyGuardrail** yourself
  with `source` set to `INPUT` (check the user's text) or `OUTPUT` (check the model's reply).
- When a guardrail blocks something, the app returns a custom message that you set.

## Things to know
- Guardrails are charged separately from the model, per text unit.
- Each check adds latency to a request.
- The prompt attack filter only checks text marked as user input. Instructions hidden in retrieved documents
  (indirect prompt injection) are not covered by it.
- A guardrail belongs to one AWS region.

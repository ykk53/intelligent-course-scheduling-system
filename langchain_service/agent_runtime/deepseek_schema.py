"""DeepSeek beta tool grammar adapter; local Pydantic/Java bounds remain authoritative.

Vendor subset: https://api-docs.deepseek.com/guides/tool_calls/
Unsupported length/item-count annotations are omitted only from the vendor schema.
"""
from copy import deepcopy


def strict_tool_definitions(definitions):
    descriptions_seen = set()
    def inline(schema, root, ancestors=frozenset()):
        if not isinstance(schema, dict):
            return deepcopy(schema)
        if "$ref" in schema:
            ref = schema["$ref"]
            if not isinstance(ref, str) or not ref.startswith("#/") or ref in ancestors:
                raise ValueError("Unsupported recursive or external tool schema reference")
            target = root
            for segment in ref[2:].split("/"):
                segment = segment.replace("~1", "/").replace("~0", "~")
                if not isinstance(target, dict) or segment not in target:
                    raise ValueError("Unresolved local tool schema reference")
                target = target[segment]
            if not isinstance(target, dict):
                raise ValueError("Tool schema reference must resolve to an object schema")
            merged = {**deepcopy(target), **{key: deepcopy(value) for key, value in schema.items() if key != "$ref"}}
            return inline(merged, root, ancestors | {ref})
        result = {key: deepcopy(value) for key, value in schema.items() if key not in {"$defs", "$def"}}
        if isinstance(result.get("properties"), dict):
            result["properties"] = {name: inline(value,root,ancestors) for name,value in result["properties"].items()}
        for key in ("anyOf", "allOf", "oneOf", "prefixItems"):
            if isinstance(result.get(key), list):
                result[key] = [inline(value,root,ancestors) for value in result[key]]
        for key in ("items", "additionalProperties"):
            if isinstance(result.get(key), dict):
                result[key] = inline(result[key],root,ancestors)
        return result

    def adapt(value):
        if not isinstance(value, dict):
            return deepcopy(value)
        result = deepcopy(value)
        for key in ("minLength", "maxLength", "minItems", "maxItems", "title", "default"):
            result.pop(key, None)
        # Retain identical explanatory text once; validation keywords and function descriptions stay intact.
        description = result.get("description")
        if isinstance(description, str):
            if description in descriptions_seen:
                result.pop("description")
            else:
                descriptions_seen.add(description)
        # These maps contain parameter/definition names, not schema keywords.
        # A legitimate parameter called "title" or "default" must survive.
        for key in ("properties", "$defs", "$def"):
            if isinstance(result.get(key), dict):
                result[key] = {name: adapt(schema) for name, schema in result[key].items()}
        for key in ("anyOf", "allOf", "oneOf", "prefixItems"):
            if isinstance(result.get(key), list):
                result[key] = [adapt(schema) for schema in result[key]]
        for key in ("items", "additionalProperties"):
            if isinstance(result.get(key), dict):
                result[key] = adapt(result[key])
        if result.get("type") == "object":
            result["required"] = list(result.get("properties", {}))
            result["additionalProperties"] = False
        return result

    result = deepcopy(definitions)
    for tool in result:
        tool["function"]["strict"] = True
        schema = tool["function"]["parameters"]
        # Keep the vendor wire schema explicit. Nested referenced objects were
        # observed returning undeclared fields despite the strict flag.
        tool["function"]["parameters"] = adapt(inline(schema,schema))
    return result

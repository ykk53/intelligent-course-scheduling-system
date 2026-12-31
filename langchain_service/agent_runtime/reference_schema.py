"""Bind model reference choices to this invocation's actual server-created IDs."""
from copy import deepcopy


def reference_bound_definitions(definitions, evidence, sources, candidates=None, rows=None, advice_evidence=None):
    result = deepcopy(definitions)
    evidence_options = sorted(value for value in evidence if isinstance(value, str))
    source_options = sorted(value for value in sources if isinstance(value, str))
    candidate_options = sorted(candidates or [])
    row_options = sorted(rows or [])
    advice_options = sorted(advice_evidence or evidence_options)

    def walk(schema, *, submission):
        if not isinstance(schema, dict):
            return
        properties = schema.get("properties", {})
        for name, value in list(properties.items()):
            if submission and name == "fact_row_refs":
                if row_options:
                    value["items"]={"type":"string","enum":row_options}
                else:
                    del properties[name]
                    if name in schema.get("required",[]):schema["required"].remove(name)
            elif name == "row_ref" and row_options:
                value["enum"] = row_options
            elif submission and name == "action_proposal" and not candidate_options:
                properties[name] = {"type":"null"}
            elif submission and name == "candidate_ref" and candidate_options:
                value["enum"] = candidate_options
            elif name == "source_ref":
                description = value.get("description")
                if source_options:
                    options={"type":"string","enum":source_options}
                    properties[name]=options if value.get("type")=="string" else {"anyOf":[options,{"type":"null"}]}
                else:
                    properties[name]={"type":"null"}
                if description:
                    properties[name]["description"] = description
            elif submission and name == "evidence_refs" and evidence_options:
                value["items"] = {"type": "string", "enum": evidence_options}
            elif submission and name == "evidence_ref" and evidence_options:
                properties[name] = {"anyOf": [{"type": "string", "enum": advice_options}, {"type": "null"}]}
            elif submission and name == "focus_refs":
                if source_options:
                    value["items"] = {"type": "string", "enum": source_options}
                else:
                    # The local model supplies [] by default. Omitting this field
                    # avoids giving strict grammar an impossible empty enum.
                    del properties[name]
                    if name in schema.get("required", []):
                        schema["required"].remove(name)
            else:
                walk(value, submission=submission)
        for key in ("$defs", "$def"):
            for value in schema.get(key, {}).values():
                walk(value, submission=submission)
        for key in ("anyOf", "allOf", "oneOf"):
            for value in schema.get(key, []):
                walk(value, submission=submission)
        if isinstance(schema.get("items"), dict):
            walk(schema["items"], submission=submission)

    for tool in result:
        walk(tool["function"]["parameters"], submission=tool["function"]["name"] == "submit_result")
    return result

import unittest
from langchain_core.messages import AIMessage
from agent_runtime.v3_runtime import invoke
from test_runtime_v3 import Backend, Model, request, call, submit


class CandidateBackend(Backend):
    async def runtime_tool(self, name, args, ref, timeout):
        if name != "check_change_candidates":
            result=await super().runtime_tool(name,args,ref,timeout)
            if name=="read_timetable": result["facts"]["placements"]=[{"row_ref":"row:real"}]
            return result
        self.calls.append((name,args,ref))
        return {"status":"ok","source_ref":"source:real","evidence_refs":["ev:candidate"],
                "facts":{"candidate_ref":"candidate:real","requires_confirmation":True}}


class ProposalTests(unittest.IsolatedAsyncioTestCase):
    async def test_unobserved_row_never_reaches_checker_and_row_tools_are_hidden_before_reading(self):
        class RecordingModel(Model):
            def bind_tools(self,definitions,**options):
                if not hasattr(self,"first_tools"):self.first_tools={tool["function"]["name"] for tool in definitions}
                return super().bind_tools(definitions,**options)
        backend=CandidateBackend()
        model=RecordingModel(AIMessage(content="",tool_calls=[call("check_change_candidates",{"source_ref":"source:forged","moves":[{"row_ref":"row:forged","target_day":2,"target_start":1}]})]),submit())
        await invoke(request(runtime_context={"evidence_refs":["ev:context"],"capabilities":{"can_create_preview":True}}),model=model,backend=backend)
        self.assertFalse(backend.calls)
        self.assertNotIn("check_change_candidates",model.first_tools)
        self.assertNotIn("find_available_slots",model.first_tools)
        self.assertIn("row_source_mismatch",model.inputs[1][-1].content)

    async def test_only_actual_current_candidate_with_its_proof_can_be_submitted(self):
        backend=CandidateBackend()
        model=Model(AIMessage(content="",tool_calls=[call("read_timetable",{"semester_code":"2038-2039-1"})]),
                    AIMessage(content="",tool_calls=[call("check_change_candidates",{"source_ref":"source:real","moves":[{"row_ref":"row:real","target_day":2,"target_start":1}]})]),
                    submit(status="proposal",action_proposal={"candidate_ref":"candidate:real"},evidence_refs=["ev:candidate"]))
        result=await invoke(request(runtime_context={"evidence_refs":["ev:context"],"capabilities":{"can_create_preview":True}}),model=model,backend=backend)
        self.assertEqual("proposal",result["status"])
        self.assertEqual({"candidate_ref":"candidate:real"},result["action_proposal"])
        self.assertEqual(["read_timetable","check_change_candidates"],[call[0] for call in backend.calls])

    async def test_forged_candidate_and_model_confirmation_never_reach_backend(self):
        for action in ({"candidate_ref":"candidate:forged"},{"candidate_ref":"candidate:forged","confirmed":True}):
            backend=CandidateBackend()
            model=Model(submit(status="proposal",action_proposal=action),submit(status="proposal",action_proposal=action))
            result=await invoke(request(),model=model,backend=backend)
            self.assertEqual("failed",result["status"])
            self.assertFalse(backend.calls)

    async def test_preview_disabled_removes_checker_and_rejects_attempt_without_calling_java(self):
        backend=CandidateBackend()
        model=Model(AIMessage(content="",tool_calls=[call("check_change_candidates",{"source_ref":"source:forged","moves":[{"row_ref":"row:forged","target_day":2,"target_start":1}]})]),submit())
        await invoke(request(),model=model,backend=backend)
        self.assertFalse(backend.calls)
        self.assertNotIn("check_change_candidates",{tool["function"]["name"] for tool in model.definitions})


if __name__=="__main__": unittest.main()

import unittest
from uuid import uuid4
from agent_runtime.grounded_reply import sanitize_reply,native_fallback,FACT

class GroundedReplyFilterTest(unittest.TestCase):
    def fact(self,kind,text,proof='ev:actual'):
        return {'fact_ref':'fact:'+str(uuid4()),'kind':kind,'text':text,'evidence_refs':[proof]}
    def test_invalid_prose_is_removed_but_native_values_and_a_useful_question_remain(self):
        row=self.fact('course_block','计算机（师范）241《课程》实验课，周一第3节');ref=row['fact_ref']
        text='已执行99次调整。{{'+ref+'}}。你想先查哪个时段？'
        cleaned,changed=sanitize_reply({'text':text,'next_step':'search_slots'},{ref:row},{'计算机（师范）241','课程'})
        self.assertTrue(changed);self.assertNotIn('99',FACT.sub('',cleaned['text']));self.assertNotIn('已执行',cleaned['text']);self.assertIn('{{'+ref+'}}',cleaned['text']);self.assertIn('你想',cleaned['text'])
    def test_exact_supported_names_keep_model_wording_but_unknown_facts_are_never_restored(self):
        row=self.fact('course_block','计算机（师范）241《课程》实验课');ref=row['fact_ref']
        cleaned,changed=sanitize_reply({'text':'计算机（师范）241的记录：{{'+ref+'}}。','next_step':'none'},{ref:row},{'计算机（师范）241'})
        self.assertFalse(changed);self.assertIn('计算机（师范）241',cleaned['text'])
        wrong='fact:'+str(uuid4());cleaned,_=sanitize_reply({'text':'{{'+wrong+'}}','next_step':'none'},{ref:row},set());self.assertIsNone(cleaned)
    def test_fallback_does_not_mix_options_from_two_different_native_searches(self):
        old=self.fact('available_slot','旧时段','ev:old');summary=self.fact('availability','这次找到备选','ev:new');option=self.fact('available_slot','周一第10节','ev:new')
        impact=self.fact('availability_impact','合班影响','ev:new');catalog={f['fact_ref']:f for f in (old,summary,option,impact)}
        result=native_fallback(catalog);self.assertEqual('answer',result['status']);self.assertEqual('choose_slot',result['reply']['next_step'])
        self.assertNotIn(old['fact_ref'],result['reply']['fact_refs']);self.assertEqual(['ev:new'],result['evidence_refs']);self.assertNotIn('action_proposal',result)
    def test_a_negating_connective_cannot_reverse_a_compiled_native_fact(self):
        fact=self.fact('availability','找到可用备选');ref=fact['fact_ref']
        result,changed=sanitize_reply({'text':'并没有{{'+ref+'}}','next_step':'none'},{ref:fact},set())
        self.assertTrue(changed);self.assertEqual('{{'+ref+'}}',result['text'])
    def test_runtime_context_alone_cannot_be_used_as_a_business_result_fallback(self):
        fact=self.fact('context','今天日期');self.assertIsNone(native_fallback({fact['fact_ref']:fact}))
    def test_later_failed_search_cannot_promote_earlier_options_to_a_successful_result(self):
        summary=self.fact('availability','旧条件下找到备选','ev:old');option=self.fact('available_slot','旧条件下的周一晚间','ev:old');failure=self.fact('limitation','这次查询未完成，不能判断当前条件的可用性','ev:failure')
        catalog={fact['fact_ref']:fact for fact in (summary,option,failure)}
        reply=native_fallback(catalog,latest_read_failed=True)
        self.assertEqual('partial',reply['status']);self.assertEqual('none',reply['reply']['next_step'])
        self.assertEqual([failure['fact_ref']],reply['reply']['fact_refs']);self.assertNotIn(option['fact_ref'],reply['reply']['text'])

    def test_complete_daily_analysis_fallback_answers_with_totals_instead_of_arbitrary_rows(self):
        old=self.fact('course_block','任意一条课程明细','ev:old')
        total=self.fact('scope_total','完整范围26个课块42课时','ev:new')
        daily=self.fact('daily_totals','周一6课时、周二9课时、周三10课时、周四8课时、周五9课时','ev:new')
        catalog={fact['fact_ref']:fact for fact in (old,total,daily)}
        result=native_fallback(catalog,{'current_input':'分析每天课时'})
        self.assertEqual('answer',result['status'])
        self.assertEqual([total['fact_ref'],daily['fact_ref']],result['reply']['fact_refs'])
        self.assertEqual(['ev:new'],result['evidence_refs'])

    def test_complete_statistics_do_not_hide_an_unavailable_optimization_capability(self):
        total=self.fact('scope_total','完整范围','ev:actual');daily=self.fact('daily_totals','每天课时','ev:actual')
        capability=self.fact('optimization_unavailable','整表优化尚未启用','ev:context')
        result=native_fallback({fact['fact_ref']:fact for fact in (total,daily,capability)},{'current_input':'帮我均衡一下'})
        self.assertEqual('partial',result['status'])
        self.assertIn(capability['fact_ref'],result['reply']['fact_refs'])

    def test_later_failure_cannot_turn_old_complete_statistics_into_a_success(self):
        daily=self.fact('daily_totals','旧统计','ev:old');failure=self.fact('limitation','本次读取失败','ev:failure')
        result=native_fallback({fact['fact_ref']:fact for fact in (daily,failure)},latest_read_failed=True)
        self.assertEqual('partial',result['status'])
        self.assertEqual([failure['fact_ref']],result['reply']['fact_refs'])

if __name__=='__main__':unittest.main()

import unittest
from agent_runtime.conversation_context import read_matches, remembered_type, remembered_goal, dialogue_restates_timetable


class ConversationContextTests(unittest.TestCase):
    def setUp(self):
        self.scope={'semester_code':'2038-2039-1','source':'saved','class_name':'地信221','course_name':'算法'}
        self.context={'resuming_query':False,'task_memory':{'active_task':{'scope':self.scope,'task_type':'theory','goal':'把刚才的理论课改到下午','original_request':'把算法移到晚上','time_preferences':{'required_part':'afternoon'}}},'query_task':{'semester_code':'2038-2039-1','teacher_name':'临时查询教师'}}
        self.result={'status':'ok','scope':dict(self.scope),'facts':{'course_overview':[{'class_name':'地信221','course_name':'算法','task_type':'theory'},{'class_name':'地信221','course_name':'算法','task_type':'experimental_practical'}]}}
    def test_a_natural_continuation_keeps_type_without_the_old_resuming_query_keyword_gate(self):
        self.assertEqual('theory',remembered_type(self.context,self.result))
        self.assertEqual('把刚才的理论课改到下午',remembered_goal(self.context,self.result))
    def test_an_old_goal_or_type_never_drives_another_native_scope(self):
        for field,value in [('semester_code','2039-2040-1'),('source','latest_plan'),('draft_slot',2)]:
            changed={**self.result,'scope':{**self.scope,field:value}}
            self.assertIsNone(remembered_type(self.context,changed));self.assertEqual('',remembered_goal(self.context,changed))
        changed={'status':'ok','scope':{**self.scope,'class_name':'别班'},'facts':{'course_overview':[{'class_name':'别班','course_name':'算法','task_type':'theory'}]}}
        self.assertIsNone(remembered_type(self.context,changed));self.assertEqual('',remembered_goal(self.context,changed))
    def test_a_complete_joint_class_read_matches_the_original_class_from_fresh_native_rows(self):
        expanded={**self.result,'scope':{'semester_code':'2038-2039-1','source':'saved','class_name':'','course_id':10}}
        self.assertTrue(read_matches(self.scope,expanded));self.assertEqual('theory',remembered_type(self.context,expanded))
    def test_a_remembered_type_needs_that_type_in_the_current_native_read(self):
        changed={**self.result,'facts':{'course_overview':[{'class_name':'地信221','course_name':'算法','task_type':'experimental_practical'}]}}
        self.assertIsNone(remembered_type(self.context,changed));self.assertFalse(read_matches(self.scope,{**self.result,'status':'stale'}))
    def test_a_new_explicit_type_precedes_the_old_active_task_when_the_native_read_supports_it(self):
        self.context['task_selection']={'scope':self.scope,'task_type':'experimental_practical'}
        self.assertEqual('experimental_practical',remembered_type(self.context,self.result))
    def test_memory_recollection_does_not_license_old_timetable_facts_in_a_dialogue(self):
        self.assertFalse(dialogue_restates_timetable('你刚才选了理论课，希望改到下午。'))
        self.assertTrue(dialogue_restates_timetable('晚间备选是周一第10-11节。'))
        self.assertTrue(dialogue_restates_timetable('刚才连续2节，备选1：周二第10节。'))


if __name__=='__main__':unittest.main()

package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.service.RequirementParserClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OptimizationInputCompilationTest {
    final RequirementParserClient parser=mock(RequirementParserClient.class);
    final OptimizationInputService inputs=new OptimizationInputService(null,null,null,null,null,null,null,null,parser,null,null,null,null);
    Snapshot snapshot(String text){var s=OptimizationTimetableTest.snapshot(List.of(OptimizationTimetableTest.task(1,"甲",1,2)),List.of(OptimizationTimetableTest.p(1,"甲",1,1,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);var req=new Prepare("s",UUID.randomUUID().toString(),"OPT-TEST",Mode.BALANCE,"甲",Set.of(),Set.of(),true,12,1000L,text,null);return new Snapshot(s.version(),req,s.baselines(),s.rules(),s.currentRules(),s.catalog(),s.slots(),s.preferences(),s.inheritedRequirements(),s.effectiveRequirements(),s.solveOptions(),s.history(),s.issues(),s.candidates(),null,null,null,0,null);}
    @ParameterizedTest @ValueSource(strings={"改动更少","尽量少改动。","尽量少影响其他班级","尽量减少改动；尽量少影响其他班"})
    void knownSearchPreferencesKeepSoftSemanticsAndDoNotBecomeGlobalWeights(String text){var result=inputs.compile(snapshot(text));assertTrue(result.issues().isEmpty());assertEquals(1,result.effectiveRequirements().rules().size());assertEquals(RequirementRule.Kind.DAILY_BALANCE,result.effectiveRequirements().rules().get(0).kind());assertTrue(result.effectiveRequirements().regularWeightChoices().isEmpty());assertTrue(result.request().allowCrossClass());verifyNoInteractions(parser);}
    @Test void negatedOrUnknownControlIsNotSilentlyRemoved(){String text="不是尽量少改动";when(parser.parse(any())).thenReturn(new RequirementContracts.Parsed(List.of(),List.of(),List.of(new RequirementContracts.Coverage(text,RequirementContracts.CoverageStatus.NEEDS_INPUT,"请明确"))));assertFalse(inputs.compile(snapshot(text)).issues().isEmpty());verify(parser).parse(argThat(context->context.sourceText().equals(text)));}
}

package com.icss.backend.modules.agent.task;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.RequireRole;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;
import static com.icss.backend.modules.agent.task.Operation.*;

@RestController
@RequestMapping("/api/agent/operations")
@RequireRole({"ADMIN"})
public class OperationController {
    private final OperationService service;
    private final ImportWorkspace imports;
    public OperationController(OperationService service,ImportWorkspace imports){this.service=service;this.imports=imports;}

    @ModelAttribute public void noCache(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
    @GetMapping("/tools") public ApiResponse<List<Tool>> tools(){return ApiResponse.success(service.tools());}
    @GetMapping("/targets") public ApiResponse<List<Option>> targets(@RequestParam Action action,@RequestParam String semesterCode){
        return ApiResponse.success(service.targets(action,semesterCode));
    }
    @GetMapping public ApiResponse<List<OperationService.Recent>> recent(@RequestParam String semesterCode){
        return ApiResponse.success(service.recent(semesterCode));
    }
    @GetMapping("/{id}") public ApiResponse<View> get(@PathVariable UUID id){return ApiResponse.success(service.get(id));}
    @PostMapping("/plan") public ApiResponse<Proposal> plan(@Valid @RequestBody Goal request){
        return ApiResponse.success(service.propose(request.goal()));
    }
    @PostMapping("/preview") public ApiResponse<View> preview(@Valid @RequestBody Form form){
        return ApiResponse.success(service.preview(form,null,null));
    }
    @PostMapping("/import") public ApiResponse<View> upload(@RequestParam UUID requestId,@RequestParam String semesterCode,
                                                            @RequestParam MultipartFile file,@RequestParam(defaultValue="IMPORT") Action action,
            @RequestParam(defaultValue="true") boolean excludeInternationalStudents,
            @RequestParam(defaultValue="true") boolean autoFillCampusByGrade,
            @RequestParam(defaultValue="26") String campusGrade){
        service.access(false,false);
        if(semesterCode.isBlank() || semesterCode.length()>20)throw new BusinessException(4001,"学期无效");
        if(action!=Action.IMPORT && !action.supplementary())throw new BusinessException(4001,"导入类型不支持");
        var options=action==Action.PUBLIC_IMPORT
                ? Map.of("excludeInternationalStudents",Boolean.toString(excludeInternationalStudents))
                : Map.<String,String>of();
        var form=new Form(requestId,semesterCode,action,options);
        return ApiResponse.success(action==Action.IMPORT?service.preview(form,imports.read(file,excludeInternationalStudents,autoFillCampusByGrade,campusGrade),null):service.preview(form,null,file));
    }
    @GetMapping("/requests/{id}") public ApiResponse<View> byRequest(@PathVariable UUID id){
        return ApiResponse.success(service.byRequest(id));
    }
    @PostMapping("/{id}/verify") public ApiResponse<Drift> verify(@PathVariable UUID id,@Valid @RequestBody ReviewControl control){
        return ApiResponse.success(service.verify(id,control));
    }
    @PostMapping("/{id}/{action:pause|resume}") public ApiResponse<View> control(@PathVariable UUID id,@PathVariable String action,
            @Valid @RequestBody ReviewControl control){
        return ApiResponse.success(service.control(id,control,"resume".equals(action)));
    }
    public record Approval(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=120) String answer,
                           @jakarta.validation.constraints.NotNull @Valid Decision decision) {}
    @PostMapping("/{id}/dialog-confirm")
    public ApiResponse<View> fromDialog(@PathVariable UUID id,@Valid @RequestBody Approval request) {
        DialogConsent.require(request.answer(),service.get(id).action());
        return decide(id,"confirm",request.decision());
    }
    @PostMapping("/{id}/dialog-confirm-file")
    public ApiResponse<View> fileFromDialog(@PathVariable UUID id,@RequestParam String digest,
                                           @RequestParam String answer,@RequestParam MultipartFile file) {
        DialogConsent.require(answer,service.get(id).action());
        return confirmFile(id,digest,file);
    }
    @PostMapping("/{id}/confirm-file") public ApiResponse<View> confirmFile(@PathVariable UUID id,@RequestParam String digest,@RequestParam MultipartFile file){
        return ApiResponse.success(service.decide(id,new Decision(digest,null),true,file));
    }
    @PostMapping("/{id}/{action:confirm|cancel}") public ApiResponse<View> decide(@PathVariable UUID id,@PathVariable String action,
            @Valid @RequestBody Decision decision){
        try{return ApiResponse.success(service.decide(id,decision,"confirm".equals(action),null));}
        catch(DataIntegrityViolationException ex){throw new BusinessException(4002,"存在关联记录或唯一性冲突，已回滚");}
    }
}

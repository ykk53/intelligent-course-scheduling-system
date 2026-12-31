package com.icss.backend.modules.agent.task;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.icss.backend.modules.agent.task.PolicyLibrary.*;

@RestController
@RequestMapping("/api/agent/policies")
@RequireRole({"ADMIN","USER"})
public class PolicyController {
    private final PolicyLibrary library;
    public PolicyController(PolicyLibrary library){this.library=library;}
    @ModelAttribute public void noCache(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
    @GetMapping public ApiResponse<List<Article>> search(@RequestParam String semesterCode,
            @RequestParam(defaultValue="") String keyword,@RequestParam(defaultValue="0") int offset){
        return ApiResponse.success(library.search(semesterCode,keyword,offset));
    }
    @GetMapping("/{id}/history") @RequireRole({"ADMIN"})
    public ApiResponse<List<Article>> history(@PathVariable UUID id,@RequestParam String semesterCode){
        return ApiResponse.success(library.history(semesterCode,id));
    }
    @PostMapping("/preview") @RequireRole({"ADMIN"})
    public ApiResponse<Ticket> preview(@Valid @RequestBody Edit edit){return ApiResponse.success(library.preview(edit));}
    @PostMapping("/{id}/confirm") @RequireRole({"ADMIN"})
    public ApiResponse<Article> confirm(@PathVariable UUID id,@Valid @RequestBody Edit edit){
        return ApiResponse.success(library.confirm(id,edit));
    }
}

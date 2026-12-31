package com.icss.backend.modules.agent.task;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.RequireRole;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static com.icss.backend.modules.agent.task.TaskContracts.*;

@RestController
@RequestMapping("/api/agent")
@RequireRole({"ADMIN","USER"})
public class TaskController {
    private final TaskService tasks;
    private final ScheduledExecutorService streams=Executors.newScheduledThreadPool(2,r->{
        var t=new Thread(r,"agent-task-events");t.setDaemon(true);return t;
    });
    public TaskController(TaskService tasks) {this.tasks=tasks;}
    @PreDestroy public void close() {streams.shutdownNow();}
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    public void disconnected() {
        // The client closed its event stream. An ApiResponse cannot be written to a closed SSE response.
    }

    @ModelAttribute
    public void noCache(HttpServletResponse response) {response.setHeader("Cache-Control","private, no-store");}

    @GetMapping("/tasks/preferences")
    public ApiResponse<Preference> preference() {return ApiResponse.success(tasks.preference());}
    @PutMapping("/tasks/preferences")
    public ApiResponse<Preference> savePreference(@Valid @RequestBody Preference preference) {
        return ApiResponse.success(tasks.changePreference(preference));
    }
    @DeleteMapping("/tasks/preferences")
    public ApiResponse<Preference> resetPreference() {return ApiResponse.success(tasks.changePreference(null));}

    @GetMapping("/tools")
    public ApiResponse<Capabilities> tools() {return ApiResponse.success(tasks.tools());}
    @PostMapping("/tasks")
    public ApiResponse<Task> create(@Valid @RequestBody Create request) {return ApiResponse.success(tasks.create(request));}
    @GetMapping("/tasks")
    public ApiResponse<List<Header>> list(@RequestParam String semesterCode,@RequestParam(defaultValue="0") @Min(0) int offset) {
        return ApiResponse.success(tasks.list(semesterCode,offset));
    }
    @RequireRole({"ADMIN"})
    @GetMapping("/tasks/next-semester")
    public ApiResponse<List<String>> nextTerms() {return ApiResponse.success(tasks.nextTerms());}
    @GetMapping("/tasks/{id}")
    public ApiResponse<View> task(@PathVariable UUID id) {return ApiResponse.success(tasks.view(id));}
    @GetMapping("/tasks/{id}/checkpoints")
    public ApiResponse<List<Checkpoint>> checkpoints(@PathVariable UUID id) {return ApiResponse.success(tasks.checkpoints(id));}
    @RequireRole({"ADMIN"})
    @GetMapping("/tasks/{id}/review")
    public ApiResponse<TaskReview> review(@PathVariable UUID id,@RequestParam long revision) {
        return ApiResponse.success(tasks.review(id,revision));
    }
    @GetMapping("/tasks/{id}/artifacts")
    public ApiResponse<Artifact> artifact(@PathVariable UUID id,@RequestParam long revision) {
        return ApiResponse.success(tasks.artifact(id,revision));
    }
    @PostMapping("/tasks/{id}/{operation:messages|control|revisions|restore}")
    public ApiResponse<Task> command(@PathVariable UUID id,@PathVariable String operation,@Valid @RequestBody Command request) {
        return ApiResponse.success(tasks.command(id,operation,request));
    }
    @RequireRole({"ADMIN"})
    @PostMapping("/tasks/{id}/{operation:approve|undo}")
    public ApiResponse<Task> approval(@PathVariable UUID id,@PathVariable String operation,@Valid @RequestBody Command request) {
        return ApiResponse.success(tasks.command(id,operation,request));
    }
    public record Publication(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=120) String answer,
                              @jakarta.validation.constraints.NotNull @Valid Command command) {}
    @RequireRole({"ADMIN"})
    @PostMapping("/tasks/{id}/dialog-approve")
    public ApiResponse<Task> publish(@PathVariable UUID id,@Valid @RequestBody Publication request) {
        DialogConsent.require(request.answer(),null);
        return ApiResponse.success(tasks.command(id,"approve",request.command()));
    }
    @GetMapping(value="/tasks/{id}/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable UUID id,@RequestHeader(name="Last-Event-ID",defaultValue="0") long after,
                             HttpServletResponse response) {
        tasks.checkpoints(id);
        response.setHeader("X-Accel-Buffering","no");
        var actor=AuthContext.get();
        var stream=new SseEmitter(60000L);
        var cursor=new AtomicLong(Math.max(0,after));
        var ticks=new AtomicLong();
        var pump=streams.scheduleWithFixedDelay(()->{
            AuthContext.set(actor);
            try {
                var batch=tasks.events(id,cursor.get());
                for(var event:batch.events()) {
                    stream.send(SseEmitter.event().id(Long.toString(event.sequence())).name("task").data(event));
                    cursor.set(event.sequence());
                }
                long tick=ticks.getAndIncrement();
                if(tick%10==0)stream.send(SseEmitter.event().comment("heartbeat"));
                if(tick>=45 || batch.finished())stream.complete();
            } catch(Exception closed) {stream.complete();}
            finally {AuthContext.clear();}
        },0,1,TimeUnit.SECONDS);
        stream.onCompletion(()->pump.cancel(false));
        stream.onError(error->pump.cancel(false));
        stream.onTimeout(()->pump.cancel(false));
        return stream;
    }
}

/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package payload;
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class ControlScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        if (context.scriptId().equals("deployment-block")) {
            Class<?> probe=context.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
            ((java.util.concurrent.CountDownLatch)probe.getField("startEntered").get(null)).countDown();
            ((java.util.concurrent.CountDownLatch)probe.getField("startRelease").get(null)).await();
        }
        context.onClose(() -> context.log("DEPLOYMENT_RESOURCE_CLOSED"));
        if (context.scriptId().equals("deployment-explosive")) throw new ExplosiveException();
        if (context.scriptId().equals("deployment-bundle")) {
            context.hook(android.os.Bundle.class.getMethod("getString",String.class),"bundle",chain ->
                "code".equals(chain.arguments().get(0))?"USER_BUNDLE_HOOK":chain.proceed());
            return;
        }
        if(context.scriptId().equals("deployment-fail") && context.generation()==2) {
            Class<?> probe=context.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
            if(Boolean.TRUE.equals(probe.getField("delayFailure").get(null))) {
                ((java.util.concurrent.CountDownLatch)probe.getField("startEntered").get(null)).countDown();
                ((java.util.concurrent.CountDownLatch)probe.getField("startRelease").get(null)).await();
            }
            throw new IllegalStateException("DEPLOYMENT intentional start failure");
        }
        context.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(),"value",chain -> "g"+context.generation()+"["+chain.proceed()+"]");
        context.log("DEPLOYMENT_ENTRY_STARTED");
    }
    private static final class ExplosiveException extends Exception {
        @Override public String toString() { throw new AssertionError("Script exception diagnostics executed"); }
        @Override public String getMessage() { throw new AssertionError("Script exception message executed"); }
    }
    public void onStop(ScriptContext context) { context.log("DEPLOYMENT_STOP"); }
}

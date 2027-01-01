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

package io.github.xiaotong6666.meowscope.lookup;

import io.github.kyuubiran.ezxhelper.core.finder.MethodFinder;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.wrap.DexMethod;

/** Per-query Bridge ownership. All native-dependent data is converted before close. */
public final class DexKitLookupEngine implements LookupEngine {
    public static final class Diagnostics {
        public final long opened, closed, active;
        public final String nativeLibrary;

        Diagnostics(long opened, long closed, long active, String nativeLibrary) {
            this.opened = opened;
            this.closed = closed;
            this.active = active;
            this.nativeLibrary = nativeLibrary;
        }
    }

    private final DexKitNativeLoader nativeLoader;
    private final Consumer<LookupSource> bridgeOpened;
    private final AtomicLong opened = new AtomicLong(), closed = new AtomicLong(), active = new AtomicLong();

    public DexKitLookupEngine(DexKitNativeLoader nativeLoader) {
        this(nativeLoader, ignored -> {});
    }
    /** Internal progress observer receives metadata only; it must not run long work in production. */
    public DexKitLookupEngine(DexKitNativeLoader nativeLoader, Consumer<LookupSource> bridgeOpened) {
        this.nativeLoader = Objects.requireNonNull(nativeLoader);
        this.bridgeOpened = Objects.requireNonNull(bridgeOpened);
    }

    public Diagnostics diagnostics() {
        return new Diagnostics(opened.get(), closed.get(), active.get(), nativeLoader.loadedFrom());
    }

    @Override
    public MethodSearchResult find(MethodQuery query, ScriptTarget target) throws LookupException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Objects.requireNonNull(query);
            Objects.requireNonNull(target);
            if (query.mode() == MethodQuery.Mode.REFLECTION) return reflect(query, target);
            if (target.apkPaths().isEmpty())
                throw new LookupException(LookupException.Code.SOURCE_UNAVAILABLE, "Target has no APK sources");
            List<LookupSource> sources = new ArrayList<>();
            // Validate every split before starting any scan: incomplete coverage is never NOT_FOUND/UNIQUE.
            for (String path : target.apkPaths()) sources.add(snapshot(path));
            nativeLoader.ensureLoaded();
            List<MethodCandidate> candidates = new ArrayList<>();
            try {
                for (LookupSource source : sources) scan(query, target, source, candidates);
                for (LookupSource source : sources) verifySource(source);
                return new MethodSearchResult(candidates, sources);
            } catch (LookupException error) {
                throw error;
            } catch (Exception | LinkageError error) {
                throw new LookupException(LookupException.Code.QUERY_FAILED, "DexKit query failed", error);
            }
        }
    }

    private void scan(MethodQuery query, ScriptTarget target, LookupSource source, List<MethodCandidate> candidates)
            throws Exception {
        MethodMatcher matcher = MethodMatcher.create();
        if (query.declaringClass() != null) matcher.declaredClass(query.declaringClass());
        if (query.name() != null) matcher.name(query.name());
        if (query.returnType() != null) matcher.returnType(query.returnType());
        if (query.parameters() != null) matcher.paramTypes(query.parameters());
        if (!query.usingStrings().isEmpty()) matcher.usingStrings(query.usingStrings(), StringMatchType.Equals, false);
        if (query.requiredModifiers() != 0) matcher.modifiers(query.requiredModifiers());
        FindMethod find = FindMethod.create().matcher(matcher);
        if (query.declaringClass() == null)
            find.searchPackages(query.packagePrefix() == null ? target.packageName() : query.packagePrefix());
        DexKitBridge bridge = DexKitBridge.create(source.location());
        opened.incrementAndGet();
        active.incrementAndGet();
        try {
            bridgeOpened.accept(source);
            for (MethodData method : bridge.findMethod(find)) {
                if (!method.isMethod() || !flags(query, method.getModifiers())) continue;
                DexMethod signature = new DexMethod(method.getDescriptor());
                // Declared source and reflection signatures are checked while Bridge still exists.
                String rejection = null;
                try {
                    Method resolved = resolveSignature(signature, target);
                    if (!new DexMethod(resolved).toString().equals(method.getDescriptor())
                            || resolved.getModifiers() != method.getModifiers())
                        rejection = "DEX/reflection signature or modifiers differ";
                    else rejection = HookTargetPolicy.rejectionReason(resolved, target.classLoader());
                } catch (LookupException error) {
                    rejection = error.code() + ": " + error.getMessage();
                }
                add(candidates, candidate(signature, method.getModifiers(), source, rejection), query.limit());
            }
        } finally {
            try {
                bridge.close();
                closed.incrementAndGet();
            } finally {
                active.decrementAndGet();
            }
        }
        verifySource(source);
    }

    private MethodSearchResult reflect(MethodQuery query, ScriptTarget target) throws LookupException {
        LookupSource source =
                new LookupSource("EzXHelper", BuildConfig.EZXHELPER_VERSION, "class:" + query.declaringClass(), -1, -1);
        List<MethodCandidate> candidates = new ArrayList<>();
        try {
            Class<?> declaring = Class.forName(query.declaringClass(), false, target.classLoader());
            MethodFinder finder = MethodFinder.fromClass(declaring);
            if (query.name() != null) finder = finder.filterByName(query.name());
            for (Method method : finder.toList()) {
                if (method.getDeclaringClass() != declaring) continue;
                DexMethod signature = new DexMethod(method);
                if (!matches(query, signature, method.getModifiers())) continue;
                add(
                        candidates,
                        candidate(
                                signature,
                                method.getModifiers(),
                                source,
                                HookTargetPolicy.rejectionReason(method, target.classLoader())),
                        query.limit());
            }
            return new MethodSearchResult(candidates, Collections.singletonList(source));
        } catch (ClassNotFoundException absent) {
            return new MethodSearchResult(candidates, Collections.singletonList(source));
        } catch (LookupException error) {
            throw error;
        } catch (Exception | LinkageError error) {
            throw new LookupException(LookupException.Code.RESOLUTION_FAILED, "Reflection lookup failed", error);
        }
    }

    @Override
    public Method resolve(MethodCandidate candidate, ScriptTarget target) throws LookupException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            if (candidate.rejectionReason() != null)
                throw new LookupException(LookupException.Code.UNSUPPORTED_TARGET, candidate.rejectionReason());
            if (candidate.source().engine().equals("DexKit")) {
                boolean allowed = false;
                for (String path : target.apkPaths())
                    try {
                        if (new File(path)
                                .getCanonicalPath()
                                .equals(candidate.source().location())) allowed = true;
                    } catch (IOException error) {
                        throw new LookupException(
                                LookupException.Code.SOURCE_UNAVAILABLE, "Cannot resolve target source", error);
                    }
                if (!allowed)
                    throw new LookupException(
                            LookupException.Code.SOURCE_UNAVAILABLE, "Candidate is not from target sources");
                verifySource(candidate.source());
            }
            Method method = resolveSignature(new DexMethod(candidate.descriptor()), target);
            if (method.getModifiers() != candidate.modifiers())
                throw new LookupException(LookupException.Code.RESOLUTION_FAILED, "Method modifiers changed");
            String reason = HookTargetPolicy.rejectionReason(method, target.classLoader());
            if (reason != null) throw new LookupException(LookupException.Code.UNSUPPORTED_TARGET, reason);
            return method;
        } catch (LookupException error) {
            throw error;
        } catch (Exception | LinkageError error) {
            throw new LookupException(LookupException.Code.RESOLUTION_FAILED, "Cannot resolve candidate", error);
        }
    }

    private Method resolveSignature(DexMethod signature, ScriptTarget target) throws LookupException {
        try {
            Class<?> declaring = Class.forName(signature.getClassName(), false, target.classLoader());
            Method result = null;
            for (Method method : MethodFinder.fromClass(declaring)
                    .filterByName(signature.getName())
                    .toList()) {
                if (method.getDeclaringClass() != declaring
                        || !new DexMethod(method).toString().equals(signature.toString())) continue;
                if (result != null)
                    throw new LookupException(LookupException.Code.RESOLUTION_FAILED, "Duplicate reflection signature");
                result = method;
            }
            if (result == null)
                throw new LookupException(
                        LookupException.Code.RESOLUTION_FAILED, "Method signature is absent in target ClassLoader");
            return result;
        } catch (LookupException error) {
            throw error;
        } catch (Exception | LinkageError error) {
            throw new LookupException(
                    LookupException.Code.RESOLUTION_FAILED, "Target class/signature is unavailable", error);
        }
    }

    private static MethodCandidate candidate(
            DexMethod signature, int modifiers, LookupSource source, String rejection) {
        return new MethodCandidate(
                signature.toString(),
                signature.getClassName(),
                signature.getName(),
                signature.getParamTypeNames(),
                signature.getReturnTypeName(),
                modifiers,
                source,
                rejection);
    }

    private static boolean flags(MethodQuery query, int flags) {
        return (flags & query.requiredModifiers()) == query.requiredModifiers()
                && (flags & query.forbiddenModifiers()) == 0;
    }

    private static boolean matches(MethodQuery query, DexMethod method, int flags) {
        return (query.name() == null || query.name().equals(method.getName()))
                && (query.returnType() == null || query.returnType().equals(method.getReturnTypeName()))
                && (query.parameters() == null || query.parameters().equals(method.getParamTypeNames()))
                && flags(query, flags);
    }

    private static void add(List<MethodCandidate> candidates, MethodCandidate candidate, int limit)
            throws LookupException {
        if (candidates.size() >= limit)
            throw new LookupException(LookupException.Code.RESULT_LIMIT, "Query exceeded candidate limit " + limit);
        candidates.add(candidate);
    }

    private static LookupSource snapshot(String path) throws LookupException {
        try {
            File file = new File(path).getCanonicalFile();
            if (!file.isFile() || !file.canRead()) throw new IOException("Source is not a readable file");
            return new LookupSource(
                    "DexKit", BuildConfig.DEXKIT_VERSION, file.getPath(), file.length(), file.lastModified());
        } catch (IOException | SecurityException error) {
            throw new LookupException(LookupException.Code.SOURCE_UNAVAILABLE, "Cannot access APK source", error);
        }
    }

    private static void verifySource(LookupSource source) throws LookupException {
        LookupSource current = snapshot(source.location());
        if (current.size() != source.size() || current.modified() != source.modified())
            throw new LookupException(
                    LookupException.Code.SOURCE_CHANGED, "APK source metadata changed during/after lookup");
    }
}

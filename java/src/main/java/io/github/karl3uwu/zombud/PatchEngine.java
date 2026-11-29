package io.github.karl3uwu.zombud;
import io.github.karl3uwu.zombud.api.ZomBud;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.karl3uwu.zombud.api.Patch;
import io.github.karl3uwu.zombud.transformers.TransformedJar;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.annotation.AnnotationDescription;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.pool.TypePool;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.implementation.MethodCall;
import net.bytebuddy.implementation.MethodDelegation;
import net.bytebuddy.implementation.SuperMethodCall;
import net.bytebuddy.implementation.bind.annotation.RuntimeType;
import net.bytebuddy.matcher.ElementMatchers;

/**
 * Bytecode patching engine using ByteBuddy.
 * Handles scanning for @Patch classes and applying them via Advice or MethodDelegation.
 */
public final class PatchEngine {

    private PatchEngine() {}

    private static record PatchTarget(String className, String methodName, String descriptor) {}

    private static final List<Class<? extends Annotation>> ADVICE_ANNOTATION_TYPES = List.of(
            Advice.OnMethodEnter.class,
            Advice.OnMethodExit.class
            );

    // arguments are "non-special"
    private static final Set<String> ARGUMENT_ANNOTATIONS = Set.of(
            Advice.Argument.class.getName(),
            net.bytebuddy.implementation.bind.annotation.Argument.class.getName()
            );

    /**
     * True for a ByteBuddy binding annotation other than {@code @Argument} ({@code @This}, {@code @Return}, ...):
     * such a parameter is not one of the target method's arguments. Takes the annotation's type name so it serves
     * both reflection ({@link Annotation}) and class-file ({@link AnnotationDescription}) descriptions.
     */
    private static boolean isSpecialAnnotation(String annTypeName) {
        if (ARGUMENT_ANNOTATIONS.contains(annTypeName)) {
            return false;
        }
        return annTypeName.startsWith("net.bytebuddy.implementation.bind.annotation.") || annTypeName.startsWith("net.bytebuddy.asm.Advice");
    }

    private static Method findMethodWithAnnotation(Class<?> clazz, Class<? extends Annotation> annType) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (method.isAnnotationPresent(annType)) {
                return method;
            }
        }
        return null;
    }

    private static List<Class<?>> inferSignatureFromMethod(Method patchMethod) {
        Annotation[][] paramAnns = patchMethod.getParameterAnnotations();
        Class<?>[] paramTypes = patchMethod.getParameterTypes();
        Map<Integer, Class<?>> argumentMap = new HashMap<>();

        for (int i = 0; i < paramAnns.length; i++) {
            boolean isSpecial = false;
            int argumentIndex = -1;

            for (Annotation ann : paramAnns[i]) {
                if (isSpecialAnnotation(ann.annotationType().getName())) {
                    isSpecial = true;
                    break;
                }
                // https://javadoc.io/static/net.bytebuddy/byte-buddy/1.18.8/net/bytebuddy/implementation/bind/annotation/Argument.html
                if (ann instanceof net.bytebuddy.implementation.bind.annotation.Argument arg) {
                    argumentIndex = arg.value();
                    Class<?> paramType = paramTypes[i];
                    argumentMap.put(argumentIndex, paramType.isArray() ? paramType.getComponentType() : paramType);
                    break;
                }
            }

            if (isSpecial) continue;
            if (argumentIndex == -1) {
                argumentMap.put(i, paramTypes[i]);
            }
        }

        if (argumentMap.isEmpty()) return null;

        int maxIndex = argumentMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
        boolean hasCompleteSequence = true;
        for (int idx = 0; idx <= maxIndex; idx++) {
            if (!argumentMap.containsKey(idx)) {
                hasCompleteSequence = false;
                break;
            }
        }

        if (hasCompleteSequence) {
            List<Class<?>> sig = new ArrayList<>();
            for (int idx = 0; idx <= maxIndex; idx++) {
                sig.add(argumentMap.get(idx));
            }
            return sig;
        }
        return null;
    }

    /**
     * Apply patches using ByteBuddy, leaving out {@code skipPatchClasses} (patches that failed their
     * {@link PatchChecker} check). Transform errors reported by the agent are recorded in the {@link PatchReport}
     * under {@code modId}.
     * @param patchClassNames sorted @Patch class names from {@link io.github.karl3uwu.zombud.transformers.TransformedJar}
     * @param modLoader the class loader that defines the patch classes
     * @param transformedJar transformed mod jar contents (required for MethodDelegation into foreign class loaders)
     */
    static void applyPatches(List<String> patchClassNames, ClassLoader modLoader, TransformedJar transformedJar,
                             Set<String> skipPatchClasses, String modId, String jarName) {
        List<Class<?>> patches = new ArrayList<>();
        for (String patchClassName : patchClassNames) {
            if (skipPatchClasses != null && skipPatchClasses.contains(patchClassName)) {
                Logger.warn("Skipping patch class " + patchClassName + " (failed its load-time check)");
                continue;
            }
            try {
                Class<?> patchClass = modLoader.loadClass(patchClassName);
                Logger.info("Found patch class: " + patchClass.getName());
                patches.add(patchClass);
            } catch (ClassNotFoundException e) {
                Logger.error("Error loading patch class " + patchClassName + ": " + e.getMessage());
            }
        }
        if (patches.isEmpty()) {
            Logger.info("no patches to apply");
            return;
        }

        // Group patches by target class+method+descriptor
        Map<PatchTarget, List<Class<?>>> advicePatches = new HashMap<>();
        Map<PatchTarget, Class<?>> delegationPatches = new HashMap<>();

        for (Class<?> patch : patches) {
            Patch ann = patch.getAnnotation(Patch.class);
            if (ann == null) continue;
            if (ann.className().startsWith(ModIdentity.AGENT_PKG + ".")) {
                // refuse to patch our own classes
                String msg = "patches " + ModIdentity.DISPLAY_NAME + "'s own class " + ann.className() + "; not applied";
                Logger.warn("Skipping patch class " + patch.getName() + ": " + msg);
                reportSkippedOwnClass(modId, jarName, patch, ann, msg);
                continue;
            }

            PatchTarget target = new PatchTarget(ann.className(), ann.methodName(), ann.descriptor().trim());

            if (ann.isAdvice()) {
                advicePatches.computeIfAbsent(target, k -> new ArrayList<>()).add(patch);
            } else {
                if (delegationPatches.containsKey(target)) {
                    Logger.warn("multiple MethodDelegation patches for " + ann.className() + "." + ann.methodName() + " - only last one will apply!");
                }
                delegationPatches.put(target, patch);
            }
        }

        // Collect all target classes that need patching
        Set<String> targetClasses = new HashSet<>();
        for (PatchTarget t : advicePatches.keySet()) targetClasses.add(t.className());
        for (PatchTarget t : delegationPatches.keySet()) targetClasses.add(t.className());

        // Check which target classes are already loaded (use the JVM's Class instance, not Class.forName)
        Set<String> loadedClasses = new HashSet<>();
        Map<String, Class<?>> loadedClassByName = new HashMap<>();
        for (Class<?> c : LoaderContext.current().instrumentation.getAllLoadedClasses()) {
            String className = c.getName();
            if (targetClasses.contains(className)) {
                loadedClasses.add(className);
                loadedClassByName.putIfAbsent(className, c);
            }
        }
        if (!loadedClasses.isEmpty()) {
            Logger.info("Already loaded classes to retransform: " + loadedClasses);
        }

        Set<String> patchOnFirstLoad = new HashSet<>(targetClasses);
        patchOnFirstLoad.removeAll(loadedClasses);
        if (!patchOnFirstLoad.isEmpty()) {
            Logger.info("Patch targets not loaded yet (will instrument on first use): " + patchOnFirstLoad);
        }

        var bbLogger = AgentBuilder.Listener.StreamWriting.toSystemOut().withErrorsOnly();
        if (LoaderContext.current().verbosity > 0) {
            if (LoaderContext.current().verbosity <= 2) {
                bbLogger = AgentBuilder.Listener.StreamWriting.toSystemOut().withTransformationsOnly();
            } else { // 3+
                bbLogger = AgentBuilder.Listener.StreamWriting.toSystemOut();
            }
        }

        boolean needsRetransformPhase = !loadedClasses.isEmpty();

        AgentBuilder firstLoadBuilder = null;
        if (!patchOnFirstLoad.isEmpty()) {
            firstLoadBuilder = new AgentBuilder.Default()
                // DISABLED: weave on first define only — do not auto-retransform loaded types on installOn
                // (retransform of loaded types needs disableClassFormatChanges in phase 2).
                .with(AgentBuilder.RedefinitionStrategy.DISABLED)
                .with(bbLogger)
                .with(krlListenerFor(patchOnFirstLoad, modId, jarName));
        }

        // Already-loaded targets this mod has not retransformed yet; checked after phase 2 (upstream #119:
        // a patch on a second already-loaded class could be skipped without any message).
        Set<String> pendingRetransform = ConcurrentHashMap.newKeySet();
        pendingRetransform.addAll(loadedClasses);

        AgentBuilder loadedBuilder = null;
        if (needsRetransformPhase) {
            loadedBuilder = new AgentBuilder.Default()
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .with(bbLogger)
                .with(krlListenerFor(loadedClasses, modId, jarName))
                .with(new AgentBuilder.Listener.Adapter() {
                    @Override
                    public void onTransformation(TypeDescription td, ClassLoader cl, net.bytebuddy.utility.JavaModule jm,
                                                 boolean loaded, net.bytebuddy.dynamic.DynamicType dt) {
                        if (loaded) pendingRetransform.remove(td.getName());
                    }
                })
                .disableClassFormatChanges();
        }

        // Same rules as phase 1 but with disable — installed only for deferred targets that loaded before phase 1 could weave them.
        AgentBuilder deferredRetransformBuilder = null;
        if (!patchOnFirstLoad.isEmpty()) {
            deferredRetransformBuilder = new AgentBuilder.Default()
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .with(bbLogger)
                .with(krlListenerFor(patchOnFirstLoad, modId, jarName))
                .disableClassFormatChanges();
        }

        for (String className : targetClasses) {
            // Collect all method patches for this class
            Map<PatchTarget, List<Class<?>>> methodAdvices = new HashMap<>();
            Map<PatchTarget, Class<?>> methodDelegations = new HashMap<>();

            for (var entry : advicePatches.entrySet()) {
                if (entry.getKey().className().equals(className)) {
                    methodAdvices.put(entry.getKey(), entry.getValue());
                }
            }
            for (var entry : delegationPatches.entrySet()) {
                if (entry.getKey().className().equals(className)) {
                    methodDelegations.put(entry.getKey(), entry.getValue());
                }
            }

            final Map<PatchTarget, List<Class<?>>> classAdvices = Map.copyOf(methodAdvices);
            final Map<PatchTarget, Class<?>> classDelegations = Map.copyOf(methodDelegations);

            var patchTransform = new net.bytebuddy.agent.builder.AgentBuilder.Transformer() {
                @Override
                public net.bytebuddy.dynamic.DynamicType.Builder<?> transform(
                        net.bytebuddy.dynamic.DynamicType.Builder<?> bl,
                        net.bytebuddy.description.type.TypeDescription td,
                        ClassLoader cl,
                        net.bytebuddy.utility.JavaModule mo,
                        java.security.ProtectionDomain pd) {
                    if (cl != null && cl != modLoader && modLoader != ZomBud.class.getClassLoader()) {
                        ModJarInjector.exposePatchesInClassLoader(transformedJar, cl);
                    }

                    var result = bl;

                    // Apply stacked Advice patches per method
                    for (var entry : classAdvices.entrySet()) {
                        String methodName = entry.getKey().methodName();
                        String descriptor = entry.getKey().descriptor();
                        List<Class<?>> advices = entry.getValue();

                        Logger.info("patching " + className + "." + methodName + descriptor + " with " + advices.size() + " advice(s)");

                        // Check if method exists in the type description
                        var methods = td.getDeclaredMethods().filter(withDescriptor(SyntaxSugar.methodMatcher(methodName), descriptor));
                        if (methods.isEmpty()) {
                            Logger.warn("Method " + methodName + descriptor + " not found in " + td.getName());
                        }

                        // Apply each advice via separate .visit() calls - they stack
                        for (Class<?> adviceClass : advices) {
                            try {
                                Patch patchAnn = adviceClass.getAnnotation(Patch.class);
                                boolean strictMatch = patchAnn != null && patchAnn.strictMatch();

                                Class<?> patchClass = ModJarInjector.loadInClassLoader(adviceClass, cl);
                                ClassFileLocator locator = classFileLocator(transformedJar, modLoader);
                                patchClass = PatchTransformer.preparePatch(patchClass, td, locator);
                                if (patchClass == null) continue;

                                // Describe the patch from its bytes, not by reflection, so typed parameters
                                // (e.g. @Patch.This of the class being defined) are not loaded early.
                                TypeDescription patchType = describePatch(patchClass, locator);
                                var methodMatcher = withDescriptor(buildAdviceMethodMatcher(methodName, strictMatch, patchType), descriptor);
                                result = result.visit(Advice.to(patchType, locator).on(methodMatcher));
                                Logger.debug("Applied advice to " + className + "." + methodName);
                            } catch (Throwable e) {
                                Logger.error("ERROR: Failed to apply advice " + adviceClass.getName() + " to " + className + "." + methodName + ": " + e.getMessage());
                                reportTransformError(modId, jarName, adviceClass, className, methodName, descriptor, e);
                                if (LoaderContext.current().verbosity > 0) {
                                    Logger.printStackTrace(e);
                                }
                            }
                        }
                    }

                    // Apply MethodDelegation patches (only one per method)
                    for (var entry : classDelegations.entrySet()) {
                        String methodName = entry.getKey().methodName();
                        String descriptor = entry.getKey().descriptor();
                        Class<?> delegationClass = entry.getValue();
                        try {
                            result = applyDelegation(result, td, cl, className, methodName, descriptor, delegationClass);
                        } catch (Throwable e) {
                            Logger.error("ERROR: Failed to apply delegation " + delegationClass.getName() + " to " + className + "." + methodName + ": " + e.getMessage());
                            reportTransformError(modId, jarName, delegationClass, className, methodName, descriptor, e);
                            if (LoaderContext.current().verbosity > 0) {
                                Logger.printStackTrace(e);
                            }
                        }
                    }

                    return result;
                }
            };

            if (firstLoadBuilder != null && patchOnFirstLoad.contains(className)) {
                firstLoadBuilder = firstLoadBuilder.type(SyntaxSugar.typeMatcher(className)).transform(patchTransform);
            }
            if (deferredRetransformBuilder != null && patchOnFirstLoad.contains(className)) {
                deferredRetransformBuilder = deferredRetransformBuilder.type(SyntaxSugar.typeMatcher(className)).transform(patchTransform);
            }
            if (loadedBuilder != null && loadedClasses.contains(className)) {
                loadedBuilder = loadedBuilder.type(SyntaxSugar.typeMatcher(className)).transform(patchTransform);
            }
        }

        ClassLoader gameClassLoader = gameClassLoaderFrom(loadedClassByName);
        boolean mixedLoadedAndDeferred = !loadedClasses.isEmpty() && !patchOnFirstLoad.isEmpty();

        // Phase 1: not-yet-loaded targets — no disableClassFormatChanges (Advice may add helper methods on first define).
        if (firstLoadBuilder != null) {
            firstLoadBuilder.installOn(LoaderContext.current().instrumentation);
        }

        // Deferred targets that loaded between scan and phase-1 installOn need phase-2 retransform (with disable).
        Set<String> slipInLoaded = new HashSet<>();
        for (String name : patchOnFirstLoad) {
            if (findLoadedTargetClass(name, loadedClassByName) != null) {
                slipInLoaded.add(name);
            }
        }

        // Mixed case: define still-unloaded deferred targets through the phase-1 agent (e.g. AnimNode).
        if (mixedLoadedAndDeferred) {
            loadDeferredTargets(patchOnFirstLoad, gameClassLoader, loadedClassByName);
        }

        // Phase 2: already-loaded targets — disableClassFormatChanges restricts Advice to method-body changes only.
        if (needsRetransformPhase || !slipInLoaded.isEmpty()) {
            if (loadedBuilder != null) {
                loadedBuilder.installOn(LoaderContext.current().instrumentation);
            }
            if (deferredRetransformBuilder != null && !slipInLoaded.isEmpty()) {
                deferredRetransformBuilder.installOn(LoaderContext.current().instrumentation);
            }
            // installOn with RETRANSFORMATION already retransforms matching loaded types; explicit retransformClasses was redundant.
            if (loadedBuilder != null) {
                reportNotRetransformed(pendingRetransform, modId, jarName);
            }
        }
    }

    /** Warns (and reports) every already-loaded target that phase 2 did not retransform for this mod. */
    static void reportNotRetransformed(Set<String> notRetransformed, String modId, String jarName) {
        for (String className : new java.util.TreeSet<>(notRetransformed)) {
            String msg = "already-loaded class " + className + " was not retransformed; this mod's patches on it are not active";
            Logger.warn("Mod " + modId + ": " + msg);
            try {
                LoaderContext.current().patchReport.add(new PatchReport.Entry(
                    modId != null ? modId : "?", jarName, "", className, "", "",
                    PatchChecker.Kind.TRANSFORM_ERROR, msg, false, PatchReport.Action.CLASS_UNPATCHED));
            } catch (Throwable ignored) {
                // reporting must never break loading
            }
        }
    }

    private static void reportSkippedOwnClass(String modId, String jarName, Class<?> patch, Patch ann, String msg) {
        try {
            LoaderContext.current().patchReport.add(new PatchReport.Entry(
                modId != null ? modId : "?", jarName, patch.getName(), ann.className(), ann.methodName(),
                ann.descriptor().trim(), PatchChecker.Kind.SELF_TARGET, msg, ann.optional(),
                PatchReport.Action.PATCH_SKIPPED));
        } catch (Throwable ignored) {
            // reporting must never break loading
        }
    }

    /** Narrows a method matcher to one JVM descriptor when the patch declares one. */
    static net.bytebuddy.matcher.ElementMatcher.Junction<MethodDescription> withDescriptor(
            net.bytebuddy.matcher.ElementMatcher.Junction<MethodDescription> matcher, String descriptor) {
        if (descriptor == null || descriptor.isBlank()) {
            return matcher;
        }
        return matcher.and(ElementMatchers.hasDescriptor(descriptor.trim()));
    }

    private static net.bytebuddy.dynamic.DynamicType.Builder<?> applyDelegation(
            net.bytebuddy.dynamic.DynamicType.Builder<?> result,
            net.bytebuddy.description.type.TypeDescription td,
            ClassLoader cl,
            String className,
            String methodName,
            String descriptor,
            Class<?> delegationClass) {
        Class<?> patchClass = ModJarInjector.loadInClassLoader(delegationClass, cl);
        patchClass = PatchTransformer.preparePatch(patchClass, td);
        if (patchClass == null) return result;

        Logger.info("patching " + className + "." + methodName + descriptor + " with delegation");

        if (!methodName.equals("<init>")) {
            return result
                .method(withDescriptor(SyntaxSugar.methodMatcher(methodName), descriptor))
                .intercept(MethodDelegation.to(patchClass));
        }

        // Special handling for constructors: always use Object's constructor when overriding
        try {
            net.bytebuddy.matcher.ElementMatcher.Junction<MethodDescription> constructorMatcher;
            if (descriptor != null && !descriptor.isBlank()) {
                constructorMatcher = ElementMatchers.isConstructor().and(ElementMatchers.hasDescriptor(descriptor.trim()));
            } else {
                // Infer constructor signature from delegation method's @Argument annotations
                Method delegationMethod = findMethodWithAnnotation(patchClass, RuntimeType.class);
                List<Class<?>> inferredConstructorSignature = null;
                if (delegationMethod != null) {
                    inferredConstructorSignature = inferSignatureFromMethod(delegationMethod);
                }
                if (!Utils.isBlank(inferredConstructorSignature)) {
                    // Match constructor with specific signature
                    constructorMatcher = ElementMatchers.isConstructor()
                        .and(ElementMatchers.takesArguments(inferredConstructorSignature.toArray(new Class<?>[0])));
                } else {
                    // No signature inferred, match all constructors (fallback)
                    constructorMatcher = ElementMatchers.isConstructor();
                }
            }

            // Always use Object's constructor when overriding a constructor.
            // Field initializers will still run during object allocation (before any constructor is called).
            java.lang.reflect.Constructor<?> objectConstructor = Object.class.getDeclaredConstructor();
            return result
                .constructor(constructorMatcher)
                .intercept(MethodCall.invoke(objectConstructor)
                    .andThen(MethodDelegation.to(patchClass)));
        } catch (Throwable t) {
            Logger.error("ERROR: Could not set up constructor delegation: " + t.getMessage());
            if (LoaderContext.current().verbosity > 0) {
                Logger.printStackTrace(t);
            }
            // Fallback to SuperMethodCall
            return result
                .constructor(ElementMatchers.any())
                .intercept(SuperMethodCall.INSTANCE.andThen(MethodDelegation.to(patchClass)));
        }
    }

    /** Records an error seen while installing or transforming; the class is already loading, so only report it. */
    private static void reportTransformError(String modId, String jarName, Class<?> patchClass, String className,
                                             String methodName, String descriptor, Throwable t) {
        try {
            Patch ann = patchClass != null ? patchClass.getAnnotation(Patch.class) : null;
            LoaderContext.current().patchReport.add(new PatchReport.Entry(
                modId != null ? modId : "?",
                jarName,
                patchClass != null ? patchClass.getName() : "",
                className,
                methodName,
                descriptor,
                PatchChecker.Kind.TRANSFORM_ERROR,
                String.valueOf(t.getMessage() != null ? t.getMessage() : t),
                ann != null && ann.optional(),
                PatchReport.Action.CLASS_UNPATCHED));
        } catch (Throwable ignored) {
            // never let reporting break a transformation
        }
    }

    private static ClassFileLocator classFileLocator(TransformedJar transformedJar, ClassLoader modLoader) {
        if (transformedJar == null || transformedJar.classes().isEmpty()) {
            return ClassFileLocator.ForClassLoader.of(modLoader);
        }

        return new ClassFileLocator.Compound(
            new ClassFileLocator.Simple(transformedJar.classes()),
            ClassFileLocator.ForClassLoader.of(modLoader)
        );
    }

    private static AgentBuilder.Listener krlListenerFor(Set<String> warnIfIgnoredTargets, String modId, String jarName) {
        return new AgentBuilder.Listener.Adapter() {
            @Override
            public void onTransformation(net.bytebuddy.description.type.TypeDescription td,
                                         ClassLoader cl,
                                         net.bytebuddy.utility.JavaModule jm,
                                         boolean loaded,
                                         net.bytebuddy.dynamic.DynamicType dt) {
                Logger.info("Transformed: " + td.getName() + (loaded ? " (retransformed)" : " (new load)"));
                (loaded ? LoaderContext.current().retransformedClasses : LoaderContext.current().firstLoadClasses).add(td.getName());
            }

            @Override
            public void onError(String typeName, ClassLoader cl, net.bytebuddy.utility.JavaModule jm,
                               boolean loaded, Throwable throwable) {
                Logger.error("ERROR transforming " + typeName + ": " + throwable.getMessage());
                reportTransformError(modId, jarName, null, typeName, "", "", throwable);
                Logger.printStackTrace(throwable);
            }

            @Override
            public void onIgnored(net.bytebuddy.description.type.TypeDescription td,
                                 ClassLoader cl,
                                 net.bytebuddy.utility.JavaModule jm,
                                 boolean loaded) {
                String className = td.getName();
                if (warnIfIgnoredTargets.contains(className)) {
                    Logger.error("Target class IGNORED: " + className + " (loaded=" + loaded + ")");
                }
            }
        };
    }

    private static Class<?> findLoadedTargetClass(String name, Map<String, Class<?>> known) {
        Class<?> cls = known.get(name);
        if (cls != null) {
            return cls;
        }

        for (Class<?> c : LoaderContext.current().instrumentation.getAllLoadedClasses()) {
            if (name.equals(c.getName())) {
                return c;
            }
        }

        return null;
    }

    private static ClassLoader gameClassLoaderFrom(Map<String, Class<?>> loadedGameClasses) {
        for (Class<?> c : loadedGameClasses.values()) {
            ClassLoader cl = c.getClassLoader();
            if (cl != null) {
                return cl;
            }
        }

        return ClassLoader.getSystemClassLoader();
    }

    /** First define of deferred targets after phase-1 installOn so the agent weaves Advice (mixed loaded/deferred case only). */
    private static void loadDeferredTargets(Set<String> deferred, ClassLoader cl, Map<String, Class<?>> known) {
        for (String name : deferred) {
            if (findLoadedTargetClass(name, known) != null) {
                continue;
            }

            try {
                Class.forName(name, false, cl);
                Logger.info("Loaded deferred target: " + name);
            } catch (ClassNotFoundException e) {
                Logger.error("Could not load deferred target " + name + ": " + e.getMessage());
            } catch (Exception e) {
                Logger.error("Error loading deferred target " + name + ": " + e.getMessage());
                if (LoaderContext.current().verbosity > 0) {
                    Logger.printStackTrace(e);
                }
            }
        }
    }

    /**
     * Describes a patch class from its class file bytes (the transformed jar, then the mod loader), without
     * reflection: {@code Class.getDeclaredMethods()} would load every parameter type, and a typed
     * {@code @Patch.This} of a class that is being defined right now then fails with "duplicate class definition".
     * Types the patch refers to are resolved lazily, by name, only when really needed.
     * Falls back to the loaded class when the bytes can't be found.
     */
    static TypeDescription describePatch(Class<?> patchClass, ClassFileLocator locator) {
        try {
            TypePool.Resolution res = TypePool.Default.WithLazyResolution.of(locator).describe(patchClass.getName());
            if (res.isResolved()) {
                return res.resolve();
            }
        } catch (RuntimeException e) {
            Logger.debug("could not describe patch class " + patchClass.getName() + " from its bytes: " + e);
        }
        Logger.debug("describing patch class " + patchClass.getName() + " by reflection (class file not found)");
        return TypeDescription.ForLoadedType.of(patchClass);
    }

    private static boolean isAdviceMethod(MethodDescription method) {
        for (var annType : ADVICE_ANNOTATION_TYPES) {
            if (method.getDeclaredAnnotations().isAnnotationPresent(annType)) {
                return true;
            }
        }
        return false;
    }

    /** {@code actual.isAssignableTo(expected)}; when a type can't be read, compares the names instead. */
    private static boolean isAssignableOrSameName(TypeDescription actual, TypeDescription expected) {
        try {
            return actual.isAssignableTo(expected);
        } catch (RuntimeException e) {
            return actual.getName().equals(expected.getName());
        }
    }

    /**
     * Builds the matcher that picks which target methods an advice class applies to, from the advice methods'
     * parameters ({@code @Argument} indexes and types, {@code @AllArguments}, no-arg advice).
     * {@code patchType} should come from {@link #describePatch} so no parameter type gets loaded.
     */
    static net.bytebuddy.matcher.ElementMatcher.Junction<MethodDescription> buildAdviceMethodMatcher(
            String methodName,
            boolean strictMatch,
            TypeDescription patchType) {
        var methodMatcher = SyntaxSugar.methodMatcher(methodName);

        boolean hasAllArguments = false;
        boolean hasNoParamMethod = false;
        Integer minParameterCount = null;
        List<Map<Integer, TypeDescription>> allAdviceMaps = new ArrayList<>();
        List<Boolean> allAdviceExactMatch = new ArrayList<>();

        for (MethodDescription adviceMethod : patchType.getDeclaredMethods()) {
            if (!isAdviceMethod(adviceMethod)) {
                continue;
            }

            var params = adviceMethod.getParameters();

            for (var param : params) {
                if (param.getDeclaredAnnotations().isAnnotationPresent(Advice.AllArguments.class)) {
                    hasAllArguments = true;
                }
            }

            if (params.isEmpty() && !hasAllArguments) {
                hasNoParamMethod = true;
            }

            if (!hasAllArguments) {
                Map<Integer, TypeDescription> argumentMap = new HashMap<>();
                boolean hasAnyArguments = false;
                boolean allParamsAreSpecial = !params.isEmpty();

                for (int i = 0; i < params.size(); i++) {
                    boolean isArgument = false;
                    boolean skip = false;

                    for (AnnotationDescription ann : params.get(i).getDeclaredAnnotations()) {
                        if (ann.getAnnotationType().represents(Advice.Argument.class)) {
                            isArgument = true;
                            hasAnyArguments = true;
                            allParamsAreSpecial = false;
                            int argumentIndex = ann.prepare(Advice.Argument.class).load().value();
                            TypeDescription paramType = params.get(i).getType().asErasure();
                            argumentMap.put(argumentIndex, paramType.isArray() ? paramType.getComponentType() : paramType);
                            break;
                        }

                        if (isSpecialAnnotation(ann.getAnnotationType().getName())) {
                            skip = true;
                            break;
                        }
                    }

                    if (!skip && !isArgument) {
                        allParamsAreSpecial = false;
                        argumentMap.put(i, params.get(i).getType().asErasure());
                    }
                }

                if (!argumentMap.isEmpty()) {
                    allAdviceMaps.add(argumentMap);
                    allAdviceExactMatch.add(!hasAnyArguments);
                }

                if (allParamsAreSpecial) {
                    hasNoParamMethod = true;
                }

                if (hasAnyArguments && !argumentMap.isEmpty()) {
                    int maxIndex = argumentMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
                    int requiredParamCount = maxIndex + 1;
                    if (minParameterCount == null || requiredParamCount > minParameterCount) {
                        minParameterCount = requiredParamCount;
                    }
                }
            }
        }

        if (hasAllArguments) {
            return methodMatcher;
        }

        if (hasNoParamMethod && !strictMatch && allAdviceMaps.isEmpty()) {
            return methodMatcher;
        }

        final List<Map<Integer, TypeDescription>> maps = new ArrayList<>(allAdviceMaps);
        final List<Boolean> exactMatches = new ArrayList<>(allAdviceExactMatch);
        final int minParams = (minParameterCount != null) ? minParameterCount : 0;
        final boolean strict = strictMatch;
        final boolean noParam = hasNoParamMethod;

        return methodMatcher.and(new net.bytebuddy.matcher.ElementMatcher<MethodDescription>() {
            @Override
            public boolean matches(MethodDescription target) {
                int targetParamCount = target.getParameters().size();

                // a no-arg advice matches a no-arg target (also with strictMatch)
                if (noParam && targetParamCount == 0) {
                    return true;
                }
                if (strict && noParam && maps.isEmpty() && targetParamCount > 0) {
                    return false;
                }

                boolean allArgsMatch = false;
                for (int i = 0; i < maps.size(); i++) {
                    Map<Integer, TypeDescription> argMap = maps.get(i);
                    boolean exact = exactMatches.get(i);

                    if (exact && targetParamCount != argMap.size()) continue;
                    if (!exact && targetParamCount < argMap.size()) continue;
                    if (!exact && targetParamCount < minParams) continue;

                    allArgsMatch = true;
                    for (Map.Entry<Integer, TypeDescription> entry : argMap.entrySet()) {
                        int idx = entry.getKey();
                        if (idx >= targetParamCount) {
                            allArgsMatch = false;
                            break;
                        }
                        TypeDescription expected = entry.getValue();
                        if (expected.represents(Object.class)) continue;
                        TypeDescription actual = target.getParameters().get(idx).getType().asErasure();
                        if (!isAssignableOrSameName(actual, expected)) {
                            allArgsMatch = false;
                            break;
                        }
                    }
                    if (allArgsMatch) break;
                }

                return allArgsMatch || (noParam && !strict && minParams == 0);
            }
        });
    }
}

package dev.chorreador.ingestion.parser

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import dev.chorreador.ingestion.graph.GraphClient
import org.slf4j.LoggerFactory

private val STEREOTYPE_ANNOTATIONS = setOf(
    "Component", "Service", "Repository", "Controller", "RestController", "Configuration"
)

private val MAPPING_ANNOTATIONS = mapOf(
    "GetMapping"    to "GET",
    "PostMapping"   to "POST",
    "PutMapping"    to "PUT",
    "DeleteMapping" to "DELETE",
    "PatchMapping"  to "PATCH",
    "RequestMapping" to "REQUEST"
)

/**
 * Visits a parsed CompilationUnit and writes Class, Interface, SpringBean,
 * ApiEndpoint, Method nodes plus IMPLEMENTS, INJECTS_INTO, ROUTES_TO, CALLS edges.
 *
 * M1 scope: annotation detection + node/edge upserts.
 * Qualifier/Primary resolution is a stub — full logic in M2.
 */
class SpringAnnotationResolver(private val graph: GraphClient) {

    private val log = LoggerFactory.getLogger(SpringAnnotationResolver::class.java)

    fun resolve(cu: CompilationUnit, filePath: String, checksum: String) {
        val packageName = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        cu.findAll(ClassOrInterfaceDeclaration::class.java).forEach { decl ->
            val fqn = if (packageName.isBlank()) decl.nameAsString else "$packageName.${decl.nameAsString}"
            val simpleName = decl.nameAsString
            val lineStart = decl.begin.map { it.line }.orElse(0).toLong()

            if (decl.isInterface) {
                upsertInterface(fqn, simpleName, filePath, checksum)
            } else {
                upsertClass(fqn, simpleName, filePath, lineStart, checksum)
                handleImplements(decl, fqn, packageName)
                handleStereotype(decl, fqn)
                handleEndpoints(decl, fqn, filePath, packageName)
                handleMethodCalls(decl, fqn, filePath)
            }
        }
    }

    // ── Node upserts ──────────────────────────────────────────────────────────

    private fun upsertClass(fqn: String, simpleName: String, filePath: String, lineStart: Long, checksum: String) {
        graph.execute("""
            MERGE (c:Class {fqn: '$fqn'})
            ON CREATE SET c.simpleName='$simpleName', c.filePath='${filePath.escape()}', c.lineStart=$lineStart, c.checksum='$checksum'
            ON MATCH  SET c.simpleName='$simpleName', c.filePath='${filePath.escape()}', c.lineStart=$lineStart, c.checksum='$checksum'
        """.trimIndent())
        log.debug("Upserted Class: {}", fqn)
    }

    private fun upsertInterface(fqn: String, simpleName: String, filePath: String, checksum: String) {
        graph.execute("""
            MERGE (i:Interface {fqn: '$fqn'})
            ON CREATE SET i.simpleName='$simpleName', i.filePath='${filePath.escape()}', i.checksum='$checksum'
            ON MATCH  SET i.simpleName='$simpleName', i.filePath='${filePath.escape()}', i.checksum='$checksum'
        """.trimIndent())
        log.debug("Upserted Interface: {}", fqn)
    }

    // ── Edge: IMPLEMENTS ──────────────────────────────────────────────────────

    private fun handleImplements(decl: ClassOrInterfaceDeclaration, classFqn: String, packageName: String) {
        decl.implementedTypes.forEach { iface ->
            val ifaceFqn = if (packageName.isBlank()) iface.nameAsString else "$packageName.${iface.nameAsString}"
            graph.execute("""
                MATCH (c:Class {fqn: '$classFqn'}), (i:Interface {fqn: '$ifaceFqn'})
                MERGE (c)-[:IMPLEMENTS]->(i)
            """.trimIndent())
        }
    }

    // ── SpringBean node + INJECTS_INTO edges ─────────────────────────────────

    private fun handleStereotype(decl: ClassOrInterfaceDeclaration, fqn: String) {
        val stereotype = decl.annotations
            .firstOrNull { it.nameAsString in STEREOTYPE_ANNOTATIONS }
            ?.nameAsString ?: return

        val qualifier = decl.annotations
            .firstOrNull { it.nameAsString == "Qualifier" }
            ?.let { extractSingleStringValue(it) } ?: ""

        val isPrimary = decl.annotations.any { it.nameAsString == "Primary" }

        graph.execute("""
            MERGE (b:SpringBean {fqn: '$fqn'})
            ON CREATE SET b.stereotype='@$stereotype', b.qualifier='$qualifier', b.isPrimary=$isPrimary, b.source='STEREOTYPE'
            ON MATCH  SET b.stereotype='@$stereotype', b.qualifier='$qualifier', b.isPrimary=$isPrimary, b.source='STEREOTYPE'
        """.trimIndent())

        // Autowired field injection → INJECTS_INTO edges
        decl.fields.forEach { field ->
            if (field.annotations.any { it.nameAsString == "Autowired" }) {
                val fieldTypeFqn = field.elementType.asString()
                val fieldName = field.variables.firstOrNull()?.nameAsString ?: return@forEach
                val injQualifier = field.annotations
                    .firstOrNull { it.nameAsString == "Qualifier" }
                    ?.let { extractSingleStringValue(it) } ?: ""

                upsertInjectionEdge(fqn, fieldTypeFqn, fieldName, injQualifier)
            }
        }

        // Constructor injection → INJECTS_INTO edges
        handleConstructorInjection(decl, fqn)
        // Lombok-generated constructor injection → INJECTS_INTO edges
        handleLombokInjection(decl, fqn)
    }

    // ── Constructor injection ──────────────────────────────────────────────────

    /**
     * Resolves the injection constructor and writes INJECTS_INTO edges for each
     * of its parameters.
     *
     * Selection rules (mirrors Spring's own logic):
     *  1. If exactly one constructor exists → implicitly @Autowired (Spring 4.3+).
     *  2. Otherwise → the constructor explicitly annotated with @Autowired.
     *
     * Each parameter produces two attempted MERGE statements (Class table then
     * Interface table) so that injection via an interface type — the common case —
     * is captured regardless of whether the parameter is declared as the concrete
     * class or the interface.
     */
    private fun handleConstructorInjection(decl: ClassOrInterfaceDeclaration, fqn: String) {
        val constructors = decl.constructors
        val injectionConstructor = when {
            constructors.size == 1 -> constructors[0]
            else -> constructors.firstOrNull { c -> c.annotations.any { it.nameAsString == "Autowired" } }
        } ?: return

        injectionConstructor.parameters.forEach { param ->
            val paramType = param.typeAsString
            val paramName = param.nameAsString
            val injQualifier = param.annotations
                .firstOrNull { it.nameAsString == "Qualifier" }
                ?.let { extractSingleStringValue(it) } ?: ""

            upsertInjectionEdge(fqn, paramType, paramName, injQualifier)
            log.debug("Constructor injection: {} → {} ({})", fqn, paramType, paramName)
        }
    }

    // ── Lombok constructor injection ───────────────────────────────────────────

    /**
     * Emulates Lombok's constructor generation for @RequiredArgsConstructor and
     * @AllArgsConstructor. Since Lombok operates as an annotation processor, no
     * constructor exists in the JavaParser AST — we replicate the field selection
     * rules here.
     *
     * - @RequiredArgsConstructor → all non-static final fields (Lombok's rule)
     * - @AllArgsConstructor      → all non-static fields
     *
     * Skips if source constructors exist (explicit constructor takes precedence).
     */
    private fun handleLombokInjection(decl: ClassOrInterfaceDeclaration, fqn: String) {
        // Only act when no explicit constructors are present in source
        if (decl.constructors.isNotEmpty()) return

        val annotations = decl.annotations.map { it.nameAsString }.toSet()
        val fields = decl.fields.filter { !it.isStatic }

        val injectionFields = when {
            "RequiredArgsConstructor" in annotations -> fields.filter { it.isFinal }
            "AllArgsConstructor" in annotations      -> fields
            else                                      -> return
        }

        injectionFields.forEach { field ->
            val fieldType = field.elementType.asString()
            val fieldName = field.variables.firstOrNull()?.nameAsString ?: return@forEach
            val injQualifier = field.annotations
                .firstOrNull { it.nameAsString == "Qualifier" }
                ?.let { extractSingleStringValue(it) } ?: ""

            upsertInjectionEdge(fqn, fieldType, fieldName, injQualifier)
            log.debug("Lombok injection: {} → {} ({})", fqn, fieldType, fieldName)
        }
    }

    // ── Shared injection edge writer ───────────────────────────────────────────

    private fun upsertInjectionEdge(beanFqn: String, targetType: String, fieldName: String, qualifier: String) {
        graph.execute("""
            MATCH (b:SpringBean {fqn: '$beanFqn'}), (c:Class {simpleName: '${targetType.escape()}'})
            MERGE (b)-[r:INJECTS_INTO {fieldName: '$fieldName'}]->(c)
            ON CREATE SET r.qualifier='$qualifier', r.status='RESOLVED'
            ON MATCH  SET r.qualifier='$qualifier', r.status='RESOLVED'
        """.trimIndent())
        graph.execute("""
            MATCH (b:SpringBean {fqn: '$beanFqn'}), (c:Interface {simpleName: '${targetType.escape()}'})
            MERGE (b)-[r:INJECTS_INTO {fieldName: '$fieldName'}]->(c)
            ON CREATE SET r.qualifier='$qualifier', r.status='RESOLVED'
            ON MATCH  SET r.qualifier='$qualifier', r.status='RESOLVED'
        """.trimIndent())
    }

    // ── ApiEndpoint nodes + ROUTES_TO edges ──────────────────────────────────

    private fun handleEndpoints(
        decl: ClassOrInterfaceDeclaration,
        classFqn: String,
        filePath: String,
        packageName: String
    ) {
        if (!decl.annotations.any { it.nameAsString in setOf("RestController", "Controller") }) return

        val classPath = decl.annotations
            .firstOrNull { it.nameAsString == "RequestMapping" }
            ?.let { extractSingleStringValue(it) } ?: ""

        decl.methods.forEach { method ->
            val mappingAnnotation = method.annotations
                .firstOrNull { it.nameAsString in MAPPING_ANNOTATIONS } ?: return@forEach

            val httpMethod = MAPPING_ANNOTATIONS[mappingAnnotation.nameAsString] ?: "REQUEST"
            val methodPath = extractSingleStringValue(mappingAnnotation) ?: ""
            val fullPath = normalisePath(classPath, methodPath)
            val endpointId = "${httpMethod}:${fullPath}"
            val paramTypes = method.parameters.joinToString(",") { it.typeAsString }
            val methodSig = "$classFqn#${method.nameAsString}($paramTypes)"
            val lineStart = method.begin.map { it.line }.orElse(0).toLong()

            upsertMethod(methodSig, method.nameAsString, method.typeAsString, filePath, lineStart)

            graph.execute("""
                MERGE (e:ApiEndpoint {id: '${endpointId.escape()}'})
                ON CREATE SET e.path='${fullPath.escape()}', e.httpMethod='$httpMethod', e.produces='', e.consumes=''
                ON MATCH  SET e.path='${fullPath.escape()}', e.httpMethod='$httpMethod'
            """.trimIndent())

            graph.execute("""
                MATCH (e:ApiEndpoint {id: '${endpointId.escape()}'}), (m:Method {signature: '${methodSig.escape()}'})
                MERGE (e)-[:ROUTES_TO]->(m)
            """.trimIndent())

            graph.execute("""
                MATCH (m:Method {signature: '${methodSig.escape()}'}), (c:Class {fqn: '$classFqn'})
                MERGE (m)-[:DEFINED_IN]->(c)
            """.trimIndent())
        }
    }

    private fun upsertMethod(signature: String, name: String, returnType: String, filePath: String, lineStart: Long) {
        graph.execute("""
            MERGE (m:Method {signature: '${signature.escape()}'})
            ON CREATE SET m.name='$name', m.returnType='$returnType', m.filePath='${filePath.escape()}', m.lineStart=$lineStart
            ON MATCH  SET m.name='$name', m.returnType='$returnType', m.filePath='${filePath.escape()}', m.lineStart=$lineStart
        """.trimIndent())
    }

    // ── Edge: CALLS ───────────────────────────────────────────────────────────

    private fun handleMethodCalls(decl: ClassOrInterfaceDeclaration, classFqn: String, filePath: String) {
        decl.methods.forEach { callerMethod ->
            val paramTypes = callerMethod.parameters.joinToString(",") { it.typeAsString }
            val callerSig = "$classFqn#${callerMethod.nameAsString}($paramTypes)"
            val lineStart = callerMethod.begin.map { it.line }.orElse(0).toLong()

            upsertMethod(callerSig, callerMethod.nameAsString, callerMethod.typeAsString, filePath, lineStart)

            callerMethod.findAll(MethodCallExpr::class.java).forEach { call ->
                val calleeClassFqn: String = try {
                    call.resolve().declaringType().qualifiedName
                } catch (_: Exception) {
                    classFqn
                }
                val calleeParamTypes: String = try {
                    val resolved = call.resolve()
                    (0 until resolved.numberOfParams).joinToString(",") { resolved.getParam(it).type.describe() }
                } catch (_: Exception) {
                    ""
                }
                val calleeSig = "$calleeClassFqn#${call.nameAsString}($calleeParamTypes)"
                val callLine = call.begin.map { it.line }.orElse(0).toLong()

                graph.execute("""
                    MATCH (caller:Method {signature: '${callerSig.escape()}'}),
                          (callee:Method {signature: '${calleeSig.escape()}'})
                    MERGE (caller)-[r:CALLS {callSite: $callLine}]->(callee)
                """.trimIndent())
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun extractSingleStringValue(annotation: AnnotationExpr): String? {
        return try {
            when {
                annotation.isSingleMemberAnnotationExpr ->
                    annotation.asSingleMemberAnnotationExpr().memberValue.toString().trim('"')
                annotation.isNormalAnnotationExpr ->
                    annotation.asNormalAnnotationExpr().pairs
                        .firstOrNull { it.nameAsString == "value" || it.nameAsString == "path" }
                        ?.value?.toString()?.trim('"')
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun normalisePath(classPath: String, methodPath: String): String {
        val base = classPath.trimEnd('/')
        val sub  = if (methodPath.startsWith("/")) methodPath else "/$methodPath"
        return if (base.isEmpty()) sub else "$base$sub"
    }

    private fun String.escape() = replace("'", "\\'")
}

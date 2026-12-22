package com.skillsjars.sbt

import sbt.internal.util.ManagedLogger
import sbt.librarymanagement.ModuleReport
import sbt.librarymanagement.UpdateReport

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator
import java.util.jar.JarFile
import scala.collection.mutable

private[sbt] object SkillsJarsExtractor {
  val SkillsPrefixes = List("META-INF/skills/", "META-INF/resources/skills/")

  def extract(
      skillsJars: Vector[SkillsJar],
      outputPath: Path,
      log: ManagedLogger
  ): Int = {
    require(outputPath != null, "outputPath must not be null")

    log.info(s"Extracting SkillsJars to: $outputPath")

    deleteDirectory(outputPath, log)
    Files.createDirectories(outputPath)

    log.info(s"Found ${skillsJars.size} SkillsJar(s)")

    val extractedPaths = mutable.Map.empty[String, String]
    skillsJars.foreach { jar =>
      extractSkillsJar(jar, outputPath, extractedPaths, log)
    }

    log.info("Successfully extracted SkillsJars")
    skillsJars.size
  }

  /** The jars of `report`'s configurations named `configurationNames` (every configuration when empty), transitive ones included. */
  def findSkillsJars(
      report: UpdateReport,
      configurationNames: Set[String]
  ): Vector[SkillsJar] = {
    val configurations =
      if (configurationNames.nonEmpty) {
        report.configurations.filter(config => configurationNames.contains(config.configuration.name))
      } else {
        report.configurations
      }

    val discovered = mutable.LinkedHashMap.empty[String, SkillsJar]

    configurations.foreach { config =>
      config.modules.filterNot(_.evicted).foreach { module =>
        jarFile(module).foreach { file =>
          val jar = SkillsJar(module.module.organization, module.module.name, module.module.revision, file.toPath)
          discovered.getOrElseUpdate(jar.id, jar)
        }
      }
    }

    discovered.values.toVector
  }

  private def jarFile(module: ModuleReport): Option[java.io.File] =
    module.artifacts.collectFirst {
      case (artifact, file) if artifact.`type` == "jar" || file.getName.endsWith(".jar") => file
    }

  private def extractSkillsJar(
      jar: SkillsJar,
      outputPath: Path,
      extractedPaths: mutable.Map[String, String],
      log: ManagedLogger
  ): Unit = {
    if (!Files.exists(jar.path)) {
      log.warn(s"Artifact file not found: ${jar.id}")
      return
    }

    log.info(s"Extracting: ${jar.id}")

    val skillRoots = mutable.LinkedHashMap.empty[String, String]
    withJar(jar.path) { jarFile =>
      val entries = jarFile.entries()
      while (entries.hasMoreElements) {
        val entry = entries.nextElement()
        val relativePath = stripSkillsPrefix(entry.getName)
        relativePath.foreach { path =>
          val entryPath = if (entry.isDirectory) path.stripSuffix("/") else path
          if (entryPath.nonEmpty && !isSafeRelativePath(entryPath)) {
            sys.error(s"Unsafe entry path in ${jar.id}: ${entry.getName}")
          }
        }
        if (relativePath.isDefined && entry.getName.endsWith("/SKILL.md")) {
          val skillRoot = relativePath.get.stripSuffix("/SKILL.md")
          val flattenedRoot = skillRoot.replace("/", "__")
          skillRoots.put(s"$skillRoot/", flattenedRoot)
        }
      }
    }

    withJar(jar.path) { jarFile =>
      val entries = jarFile.entries()
      while (entries.hasMoreElements) {
        val entry = entries.nextElement()
        if (!entry.isDirectory) {
          stripSkillsPrefix(entry.getName).foreach { relativePath =>
            val maybeRoot = skillRoots.collectFirst {
              case (skillRoot, flattenedRoot) if relativePath.startsWith(skillRoot) =>
                (skillRoot, flattenedRoot)
            }

            maybeRoot match {
              case Some((skillRoot, flattenedRoot)) =>
                val remainder = relativePath.substring(skillRoot.length)
                val conflictKey = s"skillsjars__${flattenedRoot}/$remainder"
                extractedPaths.get(conflictKey).foreach { existing =>
                  sys.error(
                    s"Path conflict detected: $conflictKey exists in both $existing and ${jar.id}"
                  )
                }

                val skillPath = outputPath.resolve(s"skillsjars__${flattenedRoot}").normalize()
                val targetPath = skillPath.resolve(remainder)
                if (!targetPath.normalize().startsWith(skillPath)) {
                  sys.error(s"Entry path escapes the skill directory in ${jar.id}: ${entry.getName}")
                }
                Files.createDirectories(targetPath.getParent)
                jarFile.getInputStream(entry).use { input =>
                  Files.copy(input, targetPath, StandardCopyOption.REPLACE_EXISTING)
                }
                extractedPaths.put(conflictKey, jar.id)
                log.debug(s"Extracted: $conflictKey")

              case None =>
                log.warn(s"Skipping file not under a SKILL.md root: $relativePath")
            }
          }
        }
      }
    }
  }

  private def stripSkillsPrefix(entryName: String): Option[String] =
    SkillsPrefixes.collectFirst {
      case prefix if entryName.startsWith(prefix) => entryName.substring(prefix.length)
    }

  /** A relative path of `/`-separated names, none empty, `.` or `..`, nor with a backslash, `:` or a control character. */
  private def isSafeRelativePath(path: String): Boolean =
    !path.startsWith("/") && path.split("/", -1).forall { segment =>
      segment.nonEmpty && segment != "." && segment != ".." &&
      !segment.exists(c => c == '\\' || c == ':' || Character.isISOControl(c))
    }

  private def deleteDirectory(path: Path, log: ManagedLogger): Unit = {
    if (Files.exists(path)) {
      Files
        .walk(path)
        .sorted(Comparator.reverseOrder())
        .forEach { p =>
          try Files.deleteIfExists(p)
          catch {
            case _: IOException =>
              log.warn(s"Failed to delete: $p")
          }
        }
    }
  }

  private def withJar[A](path: Path)(f: JarFile => A): A = {
    val jar = new JarFile(path.toFile)
    try f(jar)
    finally jar.close()
  }

  implicit private final class AutoCloseableOps[A <: AutoCloseable](private val resource: A)
      extends AnyVal {
    def use[B](f: A => B): B =
      try f(resource)
      finally resource.close()
  }
}

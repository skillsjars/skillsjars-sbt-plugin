import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

val prepareUnsafeRepo = taskKey[Unit]("Create SkillsJars fixtures with entry paths that escape the output directory.")
val assertSafeExtracted = taskKey[Unit]("Assert that the safe SkillsJar was extracted as expected.")
val unsafeJar = settingKey[Option[String]]("The unsafe SkillsJar to add to the Skills dependencies.")

def writeText(file: File, content: String): Unit = {
  IO.write(file, content, StandardCharsets.UTF_8, append = false)
}

def ivyContent(groupId: String, artifactId: String, version: String): String =
  s"""<ivy-module version="2.0">
     |  <info organisation="$groupId" module="$artifactId" revision="$version"/>
     |  <configurations>
     |    <conf name="default" visibility="public"/>
     |  </configurations>
     |  <publications>
     |    <artifact name="$artifactId" type="jar" ext="jar" conf="default"/>
     |  </publications>
     |</ivy-module>
     |""".stripMargin

def writeJar(jarFile: File, entries: Seq[(String, String)]): Unit = {
  IO.createDirectory(jarFile.getParentFile)
  val jar = new JarOutputStream(new FileOutputStream(jarFile))
  try {
    entries.foreach { case (path, content) =>
      jar.putNextEntry(new JarEntry(path))
      jar.write(content.getBytes(StandardCharsets.UTF_8))
      jar.closeEntry()
    }
  } finally {
    jar.close()
  }
}

def publishModule(repoRoot: File, groupId: String, artifactId: String, version: String, entries: Seq[(String, String)]): Unit = {
  val base = repoRoot / groupId / artifactId / version
  val jar = base / "jars" / s"$artifactId.jar"
  val ivy = base / "ivys" / "ivy.xml"
  writeJar(jar, entries)
  writeText(ivy, ivyContent(groupId, artifactId, version))
}

lazy val root = project
  .in(file("."))
  .settings(
    scalaVersion := "2.12.21",
    unsafeJar := None,
    libraryDependencies ++= ("safe" +: unsafeJar.value.toSeq).map { name =>
      "com.skillsjars" % name % "1.0.0" % Skills
    },
    prepareUnsafeRepo := {
      val repoRoot = Path.userHome / ".ivy2" / "local"
      val escapedAbsolute = (baseDirectory.value / "escaped-absolute.txt").getAbsolutePath
      Seq("safe", "unsafe-dotdot", "unsafe-absolute", "unsafe-backslash").foreach { name =>
        IO.delete(repoRoot / "com.skillsjars" / name)
      }

      publishModule(
        repoRoot,
        "com.skillsjars",
        "safe",
        "1.0.0",
        Seq(
          "META-INF/skills/acme/safe/SKILL.md" -> "# Safe\n",
          "META-INF/skills/acme/safe/docs/readme.md" -> "safe\n"
        )
      )

      publishModule(
        repoRoot,
        "com.skillsjars",
        "unsafe-dotdot",
        "1.0.0",
        Seq(
          "META-INF/skills/o/r/s/SKILL.md" -> "# Dot Dot\n",
          "META-INF/skills/o/r/s/../../escaped-dotdot.txt" -> "escaped\n"
        )
      )

      publishModule(
        repoRoot,
        "com.skillsjars",
        "unsafe-absolute",
        "1.0.0",
        Seq(
          "META-INF/skills/o/r/s/SKILL.md" -> "# Absolute\n",
          s"META-INF/skills/o/r/s/$escapedAbsolute" -> "escaped\n"
        )
      )

      publishModule(
        repoRoot,
        "com.skillsjars",
        "unsafe-backslash",
        "1.0.0",
        Seq(
          "META-INF/skills/o/r/s/SKILL.md" -> "# Backslash\n",
          "META-INF/skills/o/r/s/..\\..\\escaped-backslash.txt" -> "escaped\n"
        )
      )
    },
    assertSafeExtracted := {
      val skill = baseDirectory.value / "output" / "skillsjars__acme__safe"
      assert(IO.read(skill / "SKILL.md") == "# Safe\n", "SKILL.md was not extracted")
      assert(IO.read(skill / "docs" / "readme.md") == "safe\n", "docs/readme.md was not extracted")
    }
  )

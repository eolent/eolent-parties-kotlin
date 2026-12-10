plugins { id("eolent.kotlin-library") }

description = "Eolent Parties module: companies, people and who works where. The artifact an application installs."

dependencies { api(project(":parties:eolent-parties-api")) }

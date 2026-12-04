def onTagChange(initialChange, newValue, previousValue, event, executionCount):
	# The featured player died, or began a level: an ordinary Ignition script reacting to the game
	if initialChange or newValue.value is None or not newValue.value:
		return
	p = "[GameDoom]Featured/"
	level, name, death = [v.value for v in system.tag.readBlocking([p + "Map", p + "LevelName", p + "LastDeath"])]
	where = u"%s %s" % (level or "", name or "")
	if str(event.tagPath).endswith("Deaths"):
		payload = {"title": "MAN DOWN", "text": u"%s: killed by %s" % (where.strip(), death or "the level")}
	else:
		payload = {"title": "LEVEL START", "text": where.strip()}
	for s in system.perspective.getSessionInfo(projectFilter="DoomShowcase"):
		system.perspective.sendMessage("gameToast", payload, scope="session", sessionId=s.id)

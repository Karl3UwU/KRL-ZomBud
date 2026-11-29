-- KRL ZomBud session script. The agent runs it in launcher sessions only (doc/Launcher.md), right after the game
-- exposes its Java API to Lua and before the game's own Lua files load, and again after every Lua reset.
-- It doesn't need the KRLZomBud mod to be enabled.
--
--  * stage markers main-menu / in-game for the launcher's crash detection
--  * when the launcher chose the mods: the game's mods menus show a note instead of opening
--  * intent "continue": load that save once the main menu is up

KRLZomBud_SessionLua = true -- the KRLZomBud mod's own Lua then leaves the stage markers to us

local MANAGED_TEXT = "Mods are managed by the KRL launcher in this session.\nQuit the game and pick mods in the launcher to change them."

local function krl()
    return KRLZomBud
end

local function mark(stage)
    local k = krl()
    if k and k.markSessionStage then k.markSessionStage(stage) end
end

local function managed()
    local k = krl()
    return k and k.sessionControlsMods and k.sessionControlsMods()
end

local function showManagedNote()
    local w, h = 460, 140
    local x = (getCore():getScreenWidth() - w) / 2
    local y = (getCore():getScreenHeight() - h) / 2
    local modal = ISModalDialog:new(x, y, w, h, MANAGED_TEXT, false, nil, nil)
    modal:initialise()
    modal:addToUIManager()
    modal:setAlwaysOnTop(true)
end

-- Wrap a menu handler so its "MODS" item shows the note. Done lazily: the game defines these after we run.
local function wrapMods()
    if not managed() then return end
    if MainScreen and MainScreen.onMenuItemMouseDownMainMenu and not MainScreen.krlWrapped then
        local original = MainScreen.onMenuItemMouseDownMainMenu
        MainScreen.onMenuItemMouseDownMainMenu = function(item, x, y)
            if item and item.internal == "MODS" then showManagedNote(); return end
            return original(item, x, y)
        end
        MainScreen.krlWrapped = true
    end
    if NewGameScreen and NewGameScreen.onOptionMouseDown and not NewGameScreen.krlWrapped then
        local original = NewGameScreen.onOptionMouseDown
        NewGameScreen.onOptionMouseDown = function(self, button, x, y)
            if button and button.internal == "MODS" then showManagedNote(); return end
            return original(self, button, x, y)
        end
        NewGameScreen.krlWrapped = true
    end
    -- the labels keep their old handler reference: point them at the wrapped one
    if MainScreen and MainScreen.instance and MainScreen.instance.modsOption then
        MainScreen.instance.modsOption.onMouseDown = MainScreen.onMenuItemMouseDownMainMenu
    end
end

-- Intent "continue": wait a few front-end ticks so the main menu is fully built, then load the save.
local function actOnIntent()
    local k = krl()
    if not (k and k.takeSessionIntent) then return end
    local intent = k.takeSessionIntent() -- non-nil only the first time per game start
    if not intent or intent.kind ~= "continue" or not intent.save then return end
    local mode, save = string.match(intent.save, "^([^/\\]+)[/\\](.+)$")
    if not mode then return end
    local ticks = 0
    local function tick()
        ticks = ticks + 1
        if ticks < 30 then return end
        Events.OnFETick.Remove(tick)
        if MainScreen and MainScreen.continueLatestSave then
            print("[KRL] continuing save " .. mode .. "/" .. save)
            MainScreen.continueLatestSave(mode, save)
        end
    end
    Events.OnFETick.Add(tick)
end

Events.OnMainMenuEnter.Add(function()
    mark("main-menu")
    wrapMods()
    actOnIntent()
end)

Events.OnGameStart.Add(function()
    mark("in-game")
end)

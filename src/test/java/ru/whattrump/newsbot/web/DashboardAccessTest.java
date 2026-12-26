package ru.whattrump.newsbot.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class DashboardAccessTest {
    @Test void allMutationsRequireBothCredentialsAndIntent() throws Exception {
        for (String path : new String[]{"/api/drafts/7/delete","/api/sources/toggle","/api/settings",
                "/api/pause","/api/passport","/api/run","/api/editorial/profile","/api/editorial/activate","/api/editorial/settings"}) {
            assertEquals(401,request(path,"POST","localhost:8080",false,false,null));
            assertEquals(403,request(path,"POST","localhost:8080",true,false,null));
            assertEquals(403,request(path,"POST","localhost:8080",true,true,"https://outside.invalid"));
            assertEquals(204,request(path,"POST","localhost:8080",true,true,"http://localhost:8080"));
        }
        assertEquals(403,request("/api/news","GET","outside.invalid",true,false,null));
        assertEquals(401,request("/api/news","GET","127.0.0.1",false,false,null));
    }

    private int request(String path,String verb,String host,boolean auth,boolean intent,String origin)
            throws Exception {
        var req = new MockHttpServletRequest(verb,path);
        req.addHeader("Host",host);
        if (auth) req.addHeader("Authorization","Basic ZWRpdG9yOmZpeHR1cmU=");
        if (intent) req.addHeader("X-NewsBot-Action","1");
        if (origin != null) req.addHeader("Origin",origin);
        var res = new MockHttpServletResponse();
        new DashboardAccess("fixture").doFilter(req,res,(r,s) -> res.setStatus(204));
        return res.getStatus();
    }
}
